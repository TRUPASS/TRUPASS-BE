#!/bin/sh
# EC2 인스턴스 메타데이터(IMDS)에는 core 컨테이너(172.30.0.10)만 닿게 한다.
# IAM 역할 자격 증명(감사 보관소 s3:PutObject)은 IMDS로 받으므로, 같은 호스트의 다른 컨테이너(agent, mock-merchant, caddy …)는
# 이 규칙이 있으면 자격 증명을 받지 못한다. 호스트 프로세스의 IMDS 접근(OUTPUT 체인)은 막지 않는다.
#
# 컨테이너 → IMDS 트래픽은 호스트의 FORWARD 체인을 지나고, Docker는 그 앞에서 DOCKER-USER 체인을 본다. 출발지 주소는 아직
# 컨테이너 주소다(MASQUERADE는 그 뒤). core 주소는 docker-compose.prod.yml의 networks.default 설정과 같아야 한다.
#
# 여러 번 실행해도 된다. 차단이 비는 순간이 없게 새 규칙을 먼저 맨 위에 넣고(1번 core ACCEPT, 2번 DROP), 그 아래에 남은 예전
# 복사본만 지운다. 넣다가 실패하면 예전 규칙은 지우지 않은 채 실패로 끝난다(set -e).
set -eu

CORE_IP=172.30.0.10/32
IMDS=169.254.169.254/32
ACCEPT_RULE="-s $CORE_IP -d $IMDS -j ACCEPT"
DROP_RULE="-d $IMDS -j DROP"

# 부팅 때는 Docker보다 먼저 돌아서 DOCKER-USER 체인이 아직 없다. 만들어 두면 Docker가 뜰 때 그대로 쓴다.
iptables -n -L DOCKER-USER >/dev/null 2>&1 || iptables -N DOCKER-USER

# core ACCEPT를 먼저 넣고 그 바로 아래에 DROP을 넣는다. 반대 순서면 둘 사이에 core도 잠깐 막힌다.
# shellcheck disable=SC2086 # 규칙은 낱말로 나눠 넘긴다
iptables -I DOCKER-USER 1 $ACCEPT_RULE
# shellcheck disable=SC2086
iptables -I DOCKER-USER 2 $DROP_RULE

# 3번부터 같은 규칙을 찾아 아래에서 위로 지운다(위에서 지우면 번호가 당겨진다). iptables -S 의 첫 줄은 체인 선언(-N)이다.
iptables -S DOCKER-USER |
  awk -v accept="-A DOCKER-USER $ACCEPT_RULE" -v drop="-A DOCKER-USER $DROP_RULE" \
    'NR > 1 { n = NR - 1; if (n > 2 && ($0 == accept || $0 == drop)) print n }' |
  sort -rn |
  while read -r n; do
    iptables -D DOCKER-USER "$n"
  done
