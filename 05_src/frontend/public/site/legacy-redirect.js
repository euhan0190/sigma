// 예전 주소 호환: /#/… (이미 보낸 포털 초대·청구서 링크 등)는 학원관리 앱(/app/)으로 보낸다.
// 보안 정책(CSP)이 인라인 스크립트를 막으므로 별도 파일로 둔다. 화면을 그리기 전에 실행되도록 <head>에서 동기로 불러온다.
if (location.hash.indexOf('#/') === 0) location.replace('app/' + location.search + location.hash)
