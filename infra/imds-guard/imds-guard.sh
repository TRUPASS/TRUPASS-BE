#!/bin/sh
# EC2 인스턴스 메타데이터(IMDS)에는 core 컨테이너(172.30.0.10)만 닿게 한다.
# IAM 역할 자격 증명(감사 보관소 s3:PutObject)은 IMDS로 받으므로, 같은 호스트의 다른 컨테이너(agent, mock-merchant, caddy …)는
# 이 규칙이 있으면 자격 증명을 받지 못한다. 호스트 프로세스의 IMDS 접근(OUTPUT 체인)은 막지 않는다.
#
# 컨테이너 → IMDS 트래픽은 호스트의 FORWARD 체인을 지나고, Docker는 그 앞에서 DOCKER-USER 체인을 본다. 출발지 주소는 아직
# 컨테이너 주소다(MASQUERADE는 그 뒤). core 주소는 docker-compose.prod.yml의 networks.default 설정과 같아야 한다.
#
# 여러 번 실행해도 된다. 지운 뒤 순서대로 다시 넣는다: 맨 위 core ACCEPT, 그 아래 나머지 DROP.
set -eu

CORE_IP=172.30.0.10/32
IMDS=169.254.169.254/32

while iptables -D DOCKER-USER -s "$CORE_IP" -d "$IMDS" -j ACCEPT 2>/dev/null; do :; done
while iptables -D DOCKER-USER -d "$IMDS" -j DROP 2>/dev/null; do :; done
iptables -I DOCKER-USER 1 -d "$IMDS" -j DROP
iptables -I DOCKER-USER 1 -s "$CORE_IP" -d "$IMDS" -j ACCEPT
