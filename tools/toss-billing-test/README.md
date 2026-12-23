# 토스 자동결제(빌링) 테스트

토스 테스트 상점에 실제로 붙어서 빌링키 발급 → 자동결제 → 취소 → 빌링키 삭제를 확인한다. 테스트 키라 돈은 빠지지 않는다.

1. [토스페이먼츠 개발자센터](https://developers.tosspayments.com) → API 키 → **API 개별 연동 키**의 테스트 키를 확인한다(결제위젯 키 `test_gck_`/`test_gsk_`는 자동결제에 쓸 수 없다).
2. 저장소 루트 `.env`에 `TOSS_SECRET_KEY=test_sk_...`를 넣는다. 클라이언트 키(`test_ck_`)는 이 페이지에만 넣는다.
3. 이 폴더에서 페이지를 띄우고 http://localhost:5174 를 연다.

   ```bash
   cd tools/toss-billing-test && python3 -m http.server 5174 --bind 127.0.0.1
   ```

4. 클라이언트 키를 넣고 카드를 등록한다. 본인인증 번호는 `000000`, 카드번호는 앞 6자리만 실제 카드와 맞으면 된다(국내 카드만).
5. 돌아온 페이지에 나온 명령 중 **하나**를 저장소 루트에서 실행한다. authKey는 한 번만 쓸 수 있어서 실패하거나 다른 명령도 보려면 4번부터 다시 한다.
   - ① `TossBillingLiveTest`(`TOSS_LIVE_AUTH_KEY` · `TOSS_LIVE_CUSTOMER_KEY`): 토스 클라이언트만 확인한다(발급 → 자동결제 → 같은 멱등 키 재요청 → 일부 취소 → 같은 멱등 키로 취소 재요청 → 나머지 취소 → 이미 취소된 결제 전액 취소 → 합계 · 거래 내역 조회(결제 대사) → 삭제 → 삭제한 키로 결제 거절).
   - ② `PaymentMethodTossLiveTest`(`TOSS_LIVE_API_AUTH_KEY` · `TOSS_LIVE_API_CUSTOMER_KEY`): 우리 API 전체를 확인한다(`POST /payment-methods` → DB에 암호화 저장 → `DELETE /payment-methods/{id}` → 목록에서 빠짐 → 삭제한 키로 결제 거절 → 다시 삭제하면 404). Testcontainers로 DB를 띄우니 Docker가 켜져 있어야 한다.

각 테스트는 자기 환경 변수가 있을 때만 돈다. 이름이 달라서 한 번의 빌드에서 같은 authKey로 두 테스트가 함께 돌지 않고, 둘 다 없으면 건너뛰어 CI에서는 돌지 않는다. 빌링키는 로그에 찍지 않는다.
