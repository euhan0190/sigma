#!/usr/bin/env python3
"""
00_constitution/2027 수업시간표.xlsx → 학생 개인 수업시간(수업시간관리) 입력.

시간표 읽는 법 (2026-12-05 원장 확인 사항 + 표 배치에서 읽은 규칙)
  - 월·수·금 본수업: A열 시각이 그 아래 행들의 시작 시각 (2:00, 3:00, 4:00 = 초등 1시간 / 5:00, 6:30, 8:00, 9:30 = 중등 1시간 30분)
  - 화·목 본수업: L열 시각(5:00, 7:00, 9:00)이 그 행부터의 시작 시각. 그 위 행은 A열 시각(3:00, 4:00)을 따른다
    (2026-12-05 원장 확인: 화목 초등은 3:00·4:00 수업, 3:30 수업은 없다 — 표의 L열 3:30 칸도 지웠다).
    화목 본수업 길이: 5:00·7:00 시작 = 2시간 (다음 시각까지). 초등은 1시간
  - 초등학생(초1~초6, 표의 학년 기준)은 요일과 상관없이 본수업 1시간 (2026-12-05 원장 지시). 시작 시각은 띠 그대로,
    뒤에 붙는 클리닉은 줄어든 본수업 끝에 붙는다
  - 클리닉: 요일 상관없이 30분 (2026-12-05 원장 확인, 처음엔 화목 1시간이었다). 본수업 바로 앞이나 바로 뒤에 붙는다.
    클리닉 이름이 놓인 시간 칸이 본수업 칸보다 위면 본수업 앞, 아래면 본수업 뒤.
  - 표의 시각은 오후 (2:00 = 14:00)

사용:
  python 12_seed_2027_schedule.py --dry-run                         # 해석 결과만 출력
  python 12_seed_2027_schedule.py --base http://138.2.114.80 --login sigma --password ... --from 2026-12-01
  python 12_seed_2027_schedule.py ... --from 2026-12-01 --elementary-only          # 초등학생만 다시 기입
  python 12_seed_2027_schedule.py ... --from 2026-12-01 --with-days 2,4            # 화·목 수업이 있는 학생만 다시 기입
  python 12_seed_2027_schedule.py ... --from 2026-12-01 --names 이재혁               # 이 학생만
기입할 때는 학생 정보의 학년이 표의 학년보다 우선한다 (초등 = 본수업 1시간 판단).
학생은 이름으로 찾는다 (같은 이름이 둘이면 중단, 없는 학생은 건너뛴다). 학생마다 --from 부터 표 내용으로 신규 기입한다 (종료일 없음, 이전 수업시간은 --from 전날로 자동 종료. 다시 돌려도 같은 결과).
"""
import argparse
import datetime as dt
import json
import re
import sys
import urllib.error
import urllib.request
from pathlib import Path

import openpyxl

XLSX = Path(__file__).resolve().parent.parent / "00_constitution" / "2027 수업시간표.xlsx"

# 요일별 (본수업 열, 클리닉 열)
DAYS = {1: ("B", "C"), 2: ("D", "E"), 3: ("F", "G"), 4: ("H", "I"), 5: ("J", "K")}
MWF = {1, 3, 5}
CLINIC_MIN = {1: 30, 3: 30, 5: 30, 2: 30, 4: 30}


def pm(t):
    """엑셀의 2:00 → 14:00 (분)"""
    return (t.hour % 12 + 12) * 60 + t.minute


def hhmm(m):
    return f"{m // 60:02d}:{m % 60:02d}"


def bands(ws, col, first_row):
    """시각 열(A/L)에서 [(시작 행, 시작 분)] — 다음 띠의 시작 행 전까지가 한 띠"""
    out = []
    for r in range(first_row, ws.max_row + 1):
        v = ws[f"{col}{r}"].value
        if isinstance(v, dt.time):
            out.append((r, pm(v)))
    return out


def band_of(bs, row):
    idx = None
    for i, (r, _) in enumerate(bs):
        if row >= r:
            idx = i
    return idx


def split_name(s):
    m = re.match(r"^\s*([^()]+?)\s*(?:\(([^)]*)\))?\s*$", str(s))
    return m.group(1).strip(), (m.group(2) or "").strip()


def parse(db_grades=None):
    """db_grades: {이름: 학생 정보의 학년} — 있으면 표의 학년 대신 쓴다 (학원이 학생 정보에서 고친 학년이 우선)"""
    db_grades = db_grades or {}
    ws = openpyxl.load_workbook(XLSX, data_only=True).active
    mwf = bands(ws, "A", 4)  # 2:00(4행) 3:00(9) 4:00(14) 5:00(19) 6:30(24) 8:00(29) 9:30(33)
    tt = bands(ws, "L", 4)  # 5:00(19) 7:00(24) 9:00(29)
    # L열 첫 시각 위 행은 A열 시각을 따른다: 3:00(9행) · 4:00(14행) — 화목 초등은 3:00·4:00 수업
    tt = [(r, m) for r, m in mwf if r < tt[0][0]] + tt

    def main_len(day, i, bs, grade):
        start = bs[i][1]
        if grade.startswith("초"):
            return 60
        if day in MWF:
            return 60 if start < 17 * 60 else 90
        return 90 if start < 17 * 60 else 120

    schedule = {}  # name -> list of slot dict
    grades = {}
    problems = []
    for day, (mc, cc) in DAYS.items():
        bs = mwf if day in MWF else tt
        mains = {}
        for r in range(4, ws.max_row + 1):
            v = ws[f"{mc}{r}"].value
            if v:
                name, grade = split_name(v)
                grades[name] = grade
                i = band_of(bs, r)
                start = bs[i][1]
                end = start + main_len(day, i, bs, db_grades.get(name) or grade)
                if name in mains:
                    problems.append(f"{day}요일 본수업 중복: {name}")
                mains[name] = (i, start, end)
                schedule.setdefault(name, []).append(
                    {"dayOfWeek": day, "startTime": hhmm(start), "endTime": hhmm(end), "kind": "LESSON"}
                )
        seen = set()
        for r in range(4, ws.max_row + 1):
            v = ws[f"{cc}{r}"].value
            if not v:
                continue
            name, grade = split_name(v)
            grades.setdefault(name, grade)
            if name in seen:
                problems.append(f"{day}요일 클리닉 중복 칸 무시: {name} ({cc}{r})")
                continue
            seen.add(name)
            if name not in mains:
                problems.append(f"{day}요일 클리닉만 있고 본수업 없음: {name} ({cc}{r})")
                continue
            i, start, end = mains[name]
            ci = band_of(bs, r)
            n = CLINIC_MIN[day]
            if ci < i:
                cs, ce = start - n, start
            elif ci > i:
                cs, ce = end, end + n
            else:
                problems.append(f"{day}요일 클리닉이 본수업과 같은 시간 칸: {name} ({cc}{r}) — 본수업 뒤로 둠")
                cs, ce = end, end + n
            schedule[name].append({"dayOfWeek": day, "startTime": hhmm(cs), "endTime": hhmm(ce), "kind": "CLINIC"})
    return schedule, grades, problems


class Api:
    def __init__(self, base):
        self.base = base.rstrip("/") + "/api/v1"
        self.token = None

    def call(self, method, path, body=None, token=None):
        req = urllib.request.Request(
            self.base + path,
            method=method,
            data=None if body is None else json.dumps(body).encode(),
            headers={"Content-Type": "application/json", **({"Authorization": "Bearer " + (token or self.token)} if (token or self.token) else {})},
        )
        try:
            with urllib.request.urlopen(req) as r:
                raw = r.read()
                return json.loads(raw) if raw else None
        except urllib.error.HTTPError as e:
            raise RuntimeError(f"{method} {path} → {e.code} {e.read().decode(errors='replace')}") from None

    def login(self, login_id, password):
        r = self.call("POST", "/auth/login", {"loginId": login_id, "password": password})
        s = self.call("POST", "/auth/tenant-session", {"tenantId": r["tenants"][0]["tenantId"]}, token=r["loginToken"])
        self.token = s["accessToken"]


DAY = ["", "월", "화", "수", "목", "금"]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--base")
    ap.add_argument("--login")
    ap.add_argument("--password")
    ap.add_argument("--from", dest="valid_from")
    ap.add_argument("--dry-run", action="store_true")
    ap.add_argument("--elementary-only", action="store_true", help="표에서 학년이 초로 시작하는 학생만 다시 기입")
    ap.add_argument("--names", help="이 학생들만 다시 기입 (쉼표로 구분)")
    ap.add_argument("--with-days", help="이 요일(예: 2,4)에 수업이 있는 학생만 다시 기입 (그 학생의 모든 요일을 표대로)")
    a = ap.parse_args()

    api = None
    db_grades = {}
    if not a.dry_run:
        api = Api(a.base)
        api.login(a.login, a.password)
        students = api.call("GET", "/academy/student-schedules")
        db_grades = {st["name"]: st["grade"] for st in students if st.get("grade")}
    schedule, grades, problems = parse(db_grades)
    grades.update(db_grades)
    if a.names:
        wanted = {x.strip() for x in a.names.split(",")}
        schedule = {n: v for n, v in schedule.items() if n in wanted}
    if a.elementary_only:
        schedule = {n: v for n, v in schedule.items() if grades.get(n, "").startswith("초")}
    if a.with_days:
        days = {int(x) for x in a.with_days.split(",")}
        schedule = {n: v for n, v in schedule.items() if any(s["dayOfWeek"] in days for s in v)}
    for name in sorted(schedule):
        slots = sorted(schedule[name], key=lambda s: (s["dayOfWeek"], s["startTime"]))
        text = ", ".join(f"{DAY[s['dayOfWeek']]} {s['startTime']}-{s['endTime']}{'(클)' if s['kind'] == 'CLINIC' else ''}" for s in slots)
        print(f"{name}({grades.get(name, '')}): {text}")
    print(f"\n학생 {len(schedule)}명, 수업시간 {sum(len(v) for v in schedule.values())}개")
    for p in problems:
        print("!", p)
    if a.dry_run:
        return

    by_name = {}
    for s in students:
        by_name.setdefault(s["name"], []).append(s)
    missing = [n for n in schedule if n not in by_name]
    dup = [n for n in schedule if len(by_name.get(n, [])) > 1]
    if dup:
        sys.exit(f"같은 이름 여러 명: {dup}")
    if missing:
        print(f"! 학생 정보에 없어 건너뜀 (학생 등록 후 다시 실행): {missing}")
    for name, slots in schedule.items():
        if name in missing:
            continue
        sid = by_name[name][0]["id"]
        api.call(
            "POST",
            f"/academy/students/{sid}/schedules",
            {"validFrom": a.valid_from, "slots": slots, "memo": "2027 수업시간표"},
        )
        print(f"OK {name}: {len(slots)}개")
    not_in_table = sorted(n for n in by_name if n not in schedule)
    if not_in_table and not a.elementary_only and not a.with_days and not a.names:
        print("시간표에 없는 재원생:", ", ".join(not_in_table))


if __name__ == "__main__":
    main()
