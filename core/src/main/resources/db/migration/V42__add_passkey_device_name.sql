-- 패스키를 등록한 기기 이름. FE가 보낸 표시용 값이고 본인 확인에는 쓰지 않는다. 보내지 않았거나 이 칸이 생기기 전에 등록했으면 비어 있다.
ALTER TABLE passkey_credentials ADD COLUMN device_name VARCHAR(100);

-- 결제 권한에 서명한 패스키의 기기 이름. 패스키를 지워도 권한 증명서에 남도록 서명할 때 복사해 둔다.
ALTER TABLE mandates ADD COLUMN passkey_device_name VARCHAR(100);
