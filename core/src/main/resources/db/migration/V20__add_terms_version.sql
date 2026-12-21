-- 약관 버전. 회원이 약관의 어느 판에 동의했는지 남긴다(TermsType.currentVersion).
-- 버전을 남기기 전에 받은 동의는 첫 판(v1)에 동의한 것으로 채운다. 기본값을 두어, 이 칸을 모르는 이전 이미지로 되돌려도 저장이 실패하지 않는다.
ALTER TABLE user_agreements ADD COLUMN version VARCHAR(20) NOT NULL DEFAULT 'v1';

-- 이력의 version: 동의(agreed = true)면 동의한 판, 거둠(false)이면 거둔 동의의 판.
ALTER TABLE user_agreement_histories ADD COLUMN version VARCHAR(20) NOT NULL DEFAULT 'v1';
