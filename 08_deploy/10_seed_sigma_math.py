"""
시그마수학교실 기초데이터 셋업 — 00_constitution/academy 의 엑셀을 읽어 학원관리 API로 넣는다.

  python 08_deploy/10_seed_sigma_math.py --base http://localhost:8080 [--admin-id admin --admin-pw ...]

하는 일 (여러 번 실행해도 이미 있는 것은 건너뛴다):
  1. (운영자 계정이 주어지면) 운영 콘솔 > 학원 개설: 시그마수학교실, 원장 sigma / sigma123!
  2. 과목 '수학'
  2-1. 강사 김성현 (원장 겸 강사) — 모든 반 담당
  3. 반 6개와 주간 시간표   ← 2025 수업시간표.xlsx '3월 기획' 시트 (2026년 3월 시간표)
  4. 학생과 월 교육비, 반 배정 ← 2026 교육비 교적부.xlsx (가장 최근 달), 출석번호 시트 = 학생 번호
  4-1. 문제집 목록 (교과서, 우공비, 쎈수학, RPM, 고쟁이 …)
  5. 학년별 진도표          ← 학년별진도표.xlsx (시트 = 학년-학기)
  6. 단원평가 점수·성취도·특이사항 ← 학생별_단원평가_성적표.xlsx
  7. 학원 일정             ← 2026 월별일정표.xlsx (일정 칸, 주간 메모, 모의고사 일정)

필요: openpyxl. 운영자 비밀번호는 환경변수 SIGMA_ADMIN_PASSWORD 로도 줄 수 있다.
"""

import argparse
import datetime as dt
import json
import os
import re
import sys
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

import openpyxl

ROOT = Path(__file__).resolve().parent.parent
DATA = ROOT / "00_constitution" / "academy"

ACADEMY = {"name": "시그마수학교실", "loginId": "sigma", "password": "sigma123!", "ownerName": "김성현"}
# 강사는 원장 한 명 (공부방) — 모든 반의 담당 강사로 지정한다
TEACHER = "김성현"

GRADE_ORDER = ["초1", "초2", "초3", "초4", "초5", "초6", "중1", "중2", "중3", "고1", "고2", "고3"]


# ---------------------------------------------------------------------------- HTTP
class Api:
    def __init__(self, base):
        self.base = base.rstrip("/") + "/api/v1"
        self.token = None

    def call(self, method, path, body=None, token=None, ok=(200, 201, 204)):
        data = None if body is None else json.dumps(body).encode("utf-8")
        req = urllib.request.Request(self.base + path, data=data, method=method)
        req.add_header("Content-Type", "application/json")
        t = token or self.token
        if t:
            req.add_header("Authorization", "Bearer " + t)
        try:
            with urllib.request.urlopen(req, timeout=60) as res:
                raw = res.read()
                return res.status, (json.loads(raw) if raw else None)
        except urllib.error.HTTPError as e:
            raw = e.read()
            try:
                detail = json.loads(raw)
            except Exception:
                detail = raw.decode("utf-8", "replace")
            if e.code in ok:
                return e.code, detail
            raise RuntimeError(f"{method} {path} → {e.code}: {detail}") from None

    def get(self, path):
        return self.call("GET", path)[1]

    def post(self, path, body=None):
        return self.call("POST", path, body)[1]

    def put(self, path, body=None):
        return self.call("PUT", path, body)[1]

    def login(self, login_id, password, platform=False):
        _, r = self.call("POST", "/auth/login", {"loginId": login_id, "password": password})
        body = {"platform": True} if platform else {"tenantId": r["tenants"][0]["tenantId"]}
        if not platform and not r["tenants"]:
            raise RuntimeError(f"{login_id}: 소속 학원이 없습니다")
        _, s = self.call("POST", "/auth/tenant-session", body, token=r["loginToken"])
        self.token = s["accessToken"]
        return r


# ---------------------------------------------------------------------------- 엑셀 공용
def txt(v):
    if v is None:
        return ""
    return re.sub(r"\s+", " ", str(v)).strip()


def split_name(s):
    """'송지호(초3)' → ('송지호', '초3')"""
    m = re.match(r"^\s*([^()]+?)\s*(?:\(([^)]*)\))?\s*$", s or "")
    return (m.group(1).strip(), (m.group(2) or "").strip() or None) if m else (s, None)


def bump_grade(g):
    """2025 시간표의 학년 → 2026 학년"""
    if g not in GRADE_ORDER:
        return g
    i = GRADE_ORDER.index(g)
    return GRADE_ORDER[min(i + 1, len(GRADE_ORDER) - 1)]


# ---------------------------------------------------------------------------- 1. 학원
def ensure_academy(api, admin_id, admin_pw):
    try:
        api.login(ACADEMY["loginId"], ACADEMY["password"])
        print(f"· 학원 계정 {ACADEMY['loginId']} 이미 있음")
        return
    except RuntimeError:
        pass
    if not admin_id or not admin_pw:
        sys.exit("학원 계정이 없습니다. --admin-id / --admin-pw(또는 SIGMA_ADMIN_PASSWORD)로 운영자 계정을 주세요.")
    op = Api(api.base[: -len("/api/v1")])
    op.login(admin_id, admin_pw, platform=True)
    op.post(
        "/platform/academies",
        {
            "loginId": ACADEMY["loginId"],
            "password": ACADEMY["password"],
            "ownerName": ACADEMY["ownerName"],
            "academy": {"name": ACADEMY["name"]},
        },
    )
    print(f"✔ 학원 개설: {ACADEMY['name']} ({ACADEMY['loginId']})")
    api.login(ACADEMY["loginId"], ACADEMY["password"])


# ---------------------------------------------------------------------------- 3. 반 (3월 기획 시간표)
def to_pm(t):
    """시간표의 2:50 · 8:00 같은 오후 시각을 24시간으로"""
    h = t.hour + 12 if t.hour < 12 else t.hour
    return f"{h:02d}:{t.minute:02d}"


def read_classes():
    ws = openpyxl.load_workbook(DATA / "2025 수업시간표.xlsx", data_only=True)["3월 기획"]
    slots = []  # (시작 행, 시각)
    for r in range(5, ws.max_row + 1):
        v = ws.cell(r, 1).value
        if isinstance(v, dt.time):
            slots.append((r, v))
    groups = {}
    for i, (row, start) in enumerate(slots):
        end_row = slots[i + 1][0] if i + 1 < len(slots) else ws.max_row + 1
        if i + 1 < len(slots):
            end = slots[i + 1][1]
        else:
            m = start.hour * 60 + start.minute + 90
            end = dt.time(m // 60, m % 60)
        for pattern, cols, days in (("월수금", (2, 4, 6), (1, 3, 5)), ("화목", (3, 5), (2, 4))):
            names = []
            for r in range(row, end_row):
                for c in cols:
                    v = txt(ws.cell(r, c).value)
                    if v and not v.startswith("*") and re.match(r"^[가-힣]{2,4}(\(.*\))?$", v):
                        name, grade = split_name(v)
                        if name not in [n for n, _ in names]:
                            names.append((name, bump_grade(grade) if grade else None))
            if names:
                key = f"{pattern} {to_pm(start)}반"
                groups[key] = {"days": days, "start": to_pm(start), "end": to_pm(end), "students": names}
    return groups


def ensure_classes(api, subject_id):
    existing = {c["name"]: c["id"] for c in api.get("/academy/class-groups")}
    result = {}
    for name, g in read_classes().items():
        grades = [gr for _, gr in g["students"] if gr]
        stage = "중등" if any(x.startswith(("중", "고")) for x in grades) else "초등"
        if name in existing:
            result[name] = existing[name]
        else:
            result[name] = api.post(
                "/academy/class-groups",
                {
                    "name": name,
                    "subjectId": subject_id,
                    "grade": None,
                    "capacity": 12,
                    "tuition": 360000 if stage == "중등" else 240000,
                    "textbook": None,
                    "schedule": [{"dayOfWeek": d, "startTime": g["start"], "endTime": g["end"]} for d in g["days"]],
                },
            )
            print(f"✔ 반: {name} ({', '.join(n for n, _ in g['students'])})")
        g["id"] = result[name]
    return read_classes(), result


def ensure_teacher(api):
    me = api.get("/auth/me")
    member = me["member"]
    if member["displayName"] != TEACHER:
        api.put(f"/academy/staff/{member['id']}", {"name": TEACHER, "roleCode": None, "phone": None, "email": None, "subject": None})
        print(f"✔ 원장 이름: {TEACHER}")
    changed = 0
    for c in api.get("/academy/class-groups"):
        if c["status"] == "ACTIVE" and c["teacherId"] != member["id"]:
            api.put(f"/academy/class-groups/{c['id']}/teacher", {"teacherId": member["id"]})
            changed += 1
    print(f"✔ 담당 강사 {TEACHER}: 반 {changed}개 지정")


# ---------------------------------------------------------------------------- 4. 학생 (교육비 교적부)
def read_students():
    wb = openpyxl.load_workbook(DATA / "2026 교육비 교적부.xlsx", data_only=True)
    ws = wb["교육비체크"]
    blocks = []  # 달별 블록 시작 행
    for r in range(1, ws.max_row + 1):
        if re.match(r"^<\s*\d+월\s*>$", txt(ws.cell(r, 2).value)):
            blocks.append(r)
    latest = blocks[-1]
    month = int(re.search(r"\d+", txt(ws.cell(latest, 2).value)).group())
    students = {}
    for r in range(latest + 2, ws.max_row + 1):
        if txt(ws.cell(r, 2).value) == "합계":
            break
        for name_col, fee_col in ((4, 5), (12, 13)):
            v = txt(ws.cell(r, name_col).value)
            fee = ws.cell(r, fee_col).value
            if v:
                name, grade = split_name(v)
                students[name] = {"grade": grade, "fee": int(fee) if isinstance(fee, (int, float)) else None}
    # 출석번호 시트: (번호, 이름) 두 묶음
    no_ws = wb["출석번호"]
    for r in range(1, no_ws.max_row + 1):
        for nc, mc in ((1, 2), (3, 4)):
            no, nm = no_ws.cell(r, nc).value, txt(no_ws.cell(r, mc).value)
            if isinstance(no, (int, float)) and nm:
                nm = re.sub(r"[a-zA-Z]+$", "", nm)
                if nm in students:
                    students[nm]["checkinNo"] = int(no)
    return month, students


def ensure_students(api, class_groups, class_ids):
    month, students = read_students()
    rows = api.get("/academy/students")
    have = {s["name"]: s for s in rows}
    class_of = {}
    for cname, g in class_groups.items():
        for n, _ in g["students"]:
            class_of.setdefault(n, []).append(cname)
    created = 0
    for name, s in students.items():
        if name in have:
            continue
        classes = class_of.get(name, [])
        tuitions = []
        if classes:
            # 교육비는 첫 반에 싣고, 나머지 반은 배정만
            for i, c in enumerate(classes):
                tuitions.append({"classGroupId": class_ids[c], "amount": (s["fee"] if i == 0 else 0)})
        elif s["fee"]:
            tuitions.append({"name": "수학 교육비", "amount": s["fee"]})
        # 출석번호(키패드 번호)를 학생 번호로. 없으면 서버가 자동으로 매긴다
        no = str(s["checkinNo"]) if s.get("checkinNo") else None
        api.post(
            "/academy/students",
            {"name": name, "grade": s["grade"], "studentNo": no, "tuitions": tuitions},
        )
        created += 1
    print(f"✔ 학생: 새로 {created}명 (교적부 {month}월 기준 {len(students)}명)")
    missing = sorted({n for g in class_groups.values() for n, _ in g["students"]} - set(students))
    if missing:
        print(f"  · 시간표에는 있으나 교적부에 없는 학생(등록 안 함): {', '.join(missing)}")
    return {s["name"]: s["id"] for s in api.get("/academy/students?status=")}


# ---------------------------------------------------------------------------- 4-1. 문제집 (진도표·성적표에 나오는 교재)
WORKBOOKS = ["교과서", "교과서 익힘책", "교과서 개념잡기", "우공비", "쎈수학", "RPM", "고쟁이", "프린트물"]


def ensure_workbooks(api):
    have = {w["name"] for w in api.get("/academy/study/workbooks")}
    added = [n for n in WORKBOOKS if n not in have]
    for n in added:
        api.post("/academy/study/workbooks", {"name": n})
    print(f"✔ 문제집: 새로 {len(added)}개 ({', '.join(added) or '모두 있음'})")


# ---------------------------------------------------------------------------- 5. 진도표
def parse_sheet_name(name):
    n = re.sub(r"\s+", "", name)
    m = re.match(r"^(초|중|고)등?(\d)[-_.](\d)$", n)
    if m:
        return f"{m.group(1)}{m.group(2)}", int(m.group(3))
    m = re.match(r"^공통수학(\d)$", n)
    if m:
        return "고1", int(m.group(1))
    return None


def read_plan_sheet(ws):
    rows = [[txt(c) for c in r] for r in ws.iter_rows(values_only=True)]
    head_at = next(i for i, r in enumerate(rows) if any(c.replace(" ", "") == "학습내용" for c in r))
    head = [c.replace(" ", "") for c in rows[head_at]]
    content_col = head.index("학습내용")
    unit_col = next(i for i, h in enumerate(head) if h in ("대단원", "단원"))
    section_col = next((i for i, h in enumerate(head) if h in ("중단원", "소단원")), None)
    units, unit, section = [], "", ""
    for r in rows[head_at + 1 :]:
        r = r + [""] * (len(head) - len(r))
        u = r[unit_col]
        if u and u != unit:
            unit, section = u, ""
        if section_col is not None and r[section_col]:
            section = r[section_col]
        c = r[content_col]
        if not c or not unit:
            continue
        if not units or units[-1]["title"] != unit:
            units.append({"title": unit, "lessons": []})
        units[-1]["lessons"].append({"section": section or None, "content": c})
    return units


def ensure_plans(api, subject_id):
    wb = openpyxl.load_workbook(DATA / "학년별진도표.xlsx", data_only=True)
    for ws in wb.worksheets:
        key = parse_sheet_name(ws.title)
        if not key:
            print(f"  · 진도표 시트 건너뜀: {ws.title}")
            continue
        units = read_plan_sheet(ws)
        r = api.put(
            "/academy/progress/plan",
            {"subjectId": subject_id, "grade": key[0], "semester": key[1], "courseName": ws.title, "removeMissing": False, "units": units},
        )
        print(f"✔ 진도표 {ws.title}: 대단원 {len(units)} · 항목 새로 {r['lessonsCreated']} / 유지 {r['lessonsKept']}")


# ---------------------------------------------------------------------------- 6. 단원평가
def unit_no(title):
    m = re.match(r"^\s*(\d+)\s*\.", title)
    return int(m.group(1)) if m else None


def ensure_scores(api, subject_id, student_ids):
    wb = openpyxl.load_workbook(DATA / "학생별_단원평가_성적표.xlsx", data_only=True)
    unknown = set()
    for ws in wb.worksheets:
        t = ws.title.replace(" ", "")
        grade = "고1" if t.startswith("공통수학") else re.match(r"^(초|중|고)(\d)", t).expand(r"\1\2")
        sheet = api.get(f"/academy/progress/scores?subjectId={subject_id}&grade={urllib.parse.quote(grade)}")
        units = sheet["units"]
        if t.startswith("공통수학"):
            m = re.search(r"\d", t)
            units = [u for u in units if u["semester"] == int(m.group())] if m else units
        rows = [list(r) for r in ws.iter_rows(values_only=True)]
        head = [txt(c) for c in rows[0]]
        cols = []
        for i, h in enumerate(head[3:], start=3):
            if not h:
                continue
            name, _ = split_name(h)
            if name in student_ids:
                cols.append((i, student_ids[name]))
            else:
                unknown.add(name)
        semester, scores, notes = 0, [], {}
        for r in rows[1:]:
            r = r + [None] * (len(head) - len(r))
            if isinstance(r[1], (int, float)):
                semester = int(r[1])
            label = txt(r[2])
            if not label:
                continue
            if label in ("성취도평가", "특이사항"):
                for i, sid in cols:
                    v = txt(r[i])
                    if v:
                        n = notes.setdefault(sid, {"studentId": sid, "achievement": None, "note": None})
                        if label == "성취도평가" and re.match(r"^[A-Ea-e]$", v):
                            n["achievement"] = v.upper()
                        elif label == "특이사항":
                            n["note"] = v
                continue
            if label in ("합계", "평균"):
                continue
            no = unit_no(label)
            cand = [u for u in units if (u["semester"] in (None, semester) or t.startswith("공통수학"))]
            unit = next((u for u in cand if u["title"].replace(" ", "") == label.replace(" ", "")), None) or next(
                (u for u in cand if no is not None and unit_no(u["title"]) == no), None
            )
            if not unit:
                print(f"  · {ws.title}: 진도표에 없는 단원 '{label}' 건너뜀")
                continue
            for i, sid in cols:
                v = r[i]
                if v is None or txt(v) == "":
                    continue
                if isinstance(v, (int, float)):
                    scores.append({"studentId": sid, "unitId": unit["id"], "score": float(v), "retest": False})
                elif "재" in txt(v):
                    scores.append({"studentId": sid, "unitId": unit["id"], "score": None, "retest": True})
        if scores:
            api.put("/academy/progress/scores", scores)
        if notes:
            api.put("/academy/progress/notes", {"subjectId": subject_id, "grade": grade, "notes": list(notes.values())})
        print(f"✔ 단원평가 {ws.title}: 점수 {len(scores)}칸, 평가·특이사항 {len(notes)}명")
    if unknown:
        print(f"  · 성적표에 있으나 등록되지 않은 학생(건너뜀): {', '.join(sorted(unknown))}")


# ---------------------------------------------------------------------------- 7. 학원 일정
def category_of(title):
    if re.search(r"특강", title):
        return "EVENT"
    if re.search(r"방학", title):
        return "CLOSED"
    if re.search(r"설날|삼일절|공휴일|추석|어린이날|광복절|개천절|한글날|성탄|New Year", title, re.I):
        return "HOLIDAY"
    if re.search(r"고사|시험|모의|기말|중간", title):
        return "EXAM"
    if re.search(r"현금영수증|시간표 짜기|학사일정", title):
        return "TASK"
    return "EVENT"


def read_events():
    wb = openpyxl.load_workbook(DATA / "2026 월별일정표.xlsx", data_only=True)
    events, seen = [], set()

    def add(start, end, title, target=None):
        title = re.sub(r"\s+", " ", title).strip(" !") if title else ""
        if not title or (start, title) in seen:
            return
        seen.add((start, title))
        events.append({"startsOn": start.isoformat(), "endsOn": end.isoformat(), "title": title, "category": category_of(title), "target": target})

    base = dt.date(2025, 12, 28)  # 첫 주 행(4행)의 일요일(B열)
    first = 4
    day_titles = {}  # 주 시작일 → 그 주 일정 칸의 제목들 (두 시트 합침)
    notes = []
    for ws_name in ("월수금반", "화목반"):
        ws = wb[ws_name]
        assert ws.cell(first, 2).value == 28, "월별일정표 첫 주가 예상(12/28)과 다릅니다"
        for r in range(first, ws.max_row + 1):
            week = base + dt.timedelta(days=7 * (r - first))
            for c in range(2, 9):
                v = ws.cell(r, c).value
                if not isinstance(v, str):
                    continue
                parts = [p.strip() for p in v.split("\n")]
                m = re.match(r"^(\d+)\s*(.*)$", parts[0])
                if not m:
                    continue
                date = week + dt.timedelta(days=c - 2)
                if int(m.group(1)) != date.day:
                    raise RuntimeError(f"{ws_name} {ws.cell(r, c).coordinate}: 날짜 {m.group(1)} ≠ {date}")
                title = " ".join(p for p in [m.group(2)] + parts[1:] if p)
                if title:
                    day_titles.setdefault(week, set()).add(title)
                    add(date, date, title)
            note = txt(ws.cell(r, 10).value)
            if note.startswith("*"):
                notes.append((week, note.lstrip("* ").strip()))
    # 주간 메모(J열 '* 중간고사')는 그 주에 같은 일정 칸이 없을 때만 주간(월~토) 일정으로
    for week, title in notes:
        if not any(title in t for t in day_titles.get(week, ())):
            add(week + dt.timedelta(days=1), week + dt.timedelta(days=6), f"{title} 기간", "중3" if "중3" in title else None)
    ws = wb["모의고사 일정"]
    for r in range(4, ws.max_row + 1):
        mon, day, org = txt(ws.cell(r, 1).value), txt(ws.cell(r, 2).value), txt(ws.cell(r, 3).value)
        mm, dd = re.match(r"(\d+)", mon), re.match(r"(\d+)", day)
        if mm and dd:
            d = dt.date(2026, int(mm.group(1)), int(dd.group(1)))
            add(d, d, f"전국모의고사 ({org})", "고등")
    return events


def ensure_events(api):
    events = read_events()
    r = api.post("/academy/events/bulk", {"events": events, "skipDuplicates": True})
    print(f"✔ 학원 일정: 새로 {r['created']}건, 이미 있음 {r['skipped']}건")


# ---------------------------------------------------------------------------- main
def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--base", default="http://localhost:8080")
    ap.add_argument("--admin-id", default=os.environ.get("SIGMA_ADMIN_LOGIN_ID", "admin"))
    ap.add_argument("--admin-pw", default=os.environ.get("SIGMA_ADMIN_PASSWORD"))
    a = ap.parse_args()
    api = Api(a.base)
    ensure_academy(api, a.admin_id, a.admin_pw)
    setup = api.get("/academy/lesson-setup")
    subject = next((s for s in setup["subjects"] if s["name"] == "수학"), None)
    subject_id = subject["id"] if subject else api.post("/academy/subjects", {"name": "수학"})["id"]
    groups, class_ids = ensure_classes(api, subject_id)
    ensure_teacher(api)
    student_ids = ensure_students(api, groups, class_ids)
    ensure_plans(api, subject_id)
    ensure_workbooks(api)
    ensure_scores(api, subject_id, student_ids)
    ensure_events(api)
    print("완료 — 로그인:", ACADEMY["loginId"], "/", ACADEMY["password"])


if __name__ == "__main__":
    main()
