# 토스 자동결제(빌링) 테스트

토스 테스트 상점에 실제로 붙어서 빌링키 발급 → 자동결제 → 빌링키 삭제를 확인한다. 테스트 키라 돈은 빠지지 않는다.

1. [토스페이먼츠 개발자센터](https://developers.tosspayments.com) → API 키 → **API 개별 연동 키**의 테스트 키를 확인한다(결제위젯 키 `test_gck_`/`test_gsk_`는 자동결제에 쓸 수 없다).
2. 저장소 루트 `.env`에 `TOSS_SECRET_KEY=test_sk_...`를 넣는다. 클라이언트 키(`test_ck_`)는 이 페이지에만 넣는다.
3. 이 폴더에서 페이지를 띄우고 http://localhost:5174 를 연다.

   ```bash
   cd tools/toss-billing-test && python3 -m http.server 5174 --bind 127.0.0.1
   ```

4. 클라이언트 키를 넣고 카드를 등록한다. 본인인증 번호는 `000000`, 카드번호는 앞 6자리만 실제 카드와 맞으면 된다(국내 카드만).
5. 돌아온 페이지에 나온 명령을 저장소 루트에서 실행한다. authKey는 한 번만 쓸 수 있어서 실패하면 4번부터 다시 한다.

`TossBillingLiveTest`는 `TOSS_LIVE_AUTH_KEY`가 없으면 건너뛰므로 CI에서는 돌지 않는다. 빌링키는 로그에 찍지 않는다.
