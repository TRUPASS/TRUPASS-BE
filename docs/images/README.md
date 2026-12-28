# 이미지와 그림

README와 문서에 쓰는 이미지다. 화면은 이 폴더에, 구조 그림은 [`docs/diagrams`](../diagrams)에 있다.

## 고치는 방법

**구조 그림 (`docs/diagrams`)**

1. 같은 이름의 `.excalidraw` 파일을 [excalidraw.com](https://excalidraw.com)에서 연다. 프로그램을 설치하거나 가입하지 않아도 된다.
2. 고친 뒤 `.excalidraw`로 저장하고, 배경을 켠 채 2배 크기 PNG로 내보내 같은 이름으로 덮어쓴다.
3. 서버 구성이나 결제 순서가 바뀌면 그림과 [아키텍처 문서](../architecture.md)를 함께 고친다.

| 그림 | 내용 |
| --- | --- |
| `architecture` | 운영 아키텍처 (EC2 · SES · IAM · 외부 서비스 · 배포) |
| `deploy` | `main`에 머지한 뒤 서버에 올라가기까지 |
| `search` | 문장 세 개가 여행 조합이 되기까지 |
| `mandate` | 결제 권한 서명과 검증 |
| `auto-payment` | AI 자동 결제 |
| `checkout` | 결제 순서와 되돌리기 |

**화면 (`docs/images`)**

로컬에서 띄운 프론트엔드와 서버로 찍고, 제목과 테두리를 붙여 한 장으로 만들었다. 외부 서비스는 예시 응답을 주는 가짜 서버로 바꿨다. 다시 찍을 때도 실제 회원의 이름 · 메일 · 카드 · 예약번호가 들어가지 않게 한다.

## 출처

사진은 모두 Wikimedia Commons에서 받았고, 화면에 맞게 자르고 줄였다. 이미지에서 사진 부분은 아래 라이선스를 그대로 따른다.

| 나오는 곳 | 원본 | 작성자 | 라이선스 |
| --- | --- | --- | --- |
| 첫 이미지와 휴대폰 첫 화면의 하늘 | [Summer above the clouds (Unsplash).jpg](https://commons.wikimedia.org/wiki/File:Summer_above_the_clouds_(Unsplash).jpg) | Liane Metzler | [CC0](https://creativecommons.org/publicdomain/zero/1.0/) |
| 검색 화면과 메일 머리의 날개 | [Wing with morning sunrise sky.jpg](https://commons.wikimedia.org/wiki/File:Wing_with_morning_sunrise_sky.jpg) | Michael | 퍼블릭 도메인 |
| 국립서양미술관 | [2018 National Museum of Western Art, Tokyo 5.jpg](https://commons.wikimedia.org/wiki/File:2018_National_Museum_of_Western_Art,_Tokyo_5.jpg) | Kakidai | [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0) |
| 도쿄도 미술관 | [Tokyo Metropolitan Art Museum 01 (15133033473).jpg](https://commons.wikimedia.org/wiki/File:Tokyo_Metropolitan_Art_Museum_01_(15133033473).jpg) | Joe Mabel | [CC BY-SA 3.0](https://creativecommons.org/licenses/by-sa/3.0) |
| 도쿄 국립박물관 | [Tokyo National Museum, Honkan 2010.jpg](https://commons.wikimedia.org/wiki/File:Tokyo_National_Museum,_Honkan_2010.jpg) | Wiiii | [CC BY-SA 3.0](https://creativecommons.org/licenses/by-sa/3.0) |
| 시노바즈 연못 | [Shinobazu Pond @ Ueno Park (14041716455).jpg](https://commons.wikimedia.org/wiki/File:Shinobazu_Pond_@_Ueno_Park_(14041716455).jpg) | Guilhem Vellut | [CC BY 2.0](https://creativecommons.org/licenses/by/2.0) |
| 우에노 스테이 인 (가상 숙소) | [Hotel Sunroute Ariake Standard Single bedroom 20110603-001.jpg](https://commons.wikimedia.org/wiki/File:Hotel_Sunroute_Ariake_Standard_Single_bedroom_20110603-001.jpg) | J o | [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0) |
| 호텔 시노바즈 우에노 (가상 숙소) | [Osaka hotel.jpg](https://commons.wikimedia.org/wiki/File:Osaka_hotel.jpg) | Aspiringshortlot | [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0) |
| 닛포리 타운 호텔 (가상 숙소) | [Dormy Inn Premium Shibuya Jingumae Hot Spring.jpg](https://commons.wikimedia.org/wiki/File:Dormy_Inn_Premium_Shibuya_Jingumae_Hot_Spring.jpg) | Syced | [CC0](https://creativecommons.org/publicdomain/zero/1.0/) |

- 숙소 이름 · 주소 · 가격과 후기 제목은 만든 것이고, 사진 속 장소와 관계없다. 시노바즈 연못 사진에 붙은 `Google Maps` 표시는 화면이 사진의 출처를 적는 자리이며, 이 사진은 Commons에서 받았다.
- 검색 중 화면의 지구본: [Natural Earth](https://www.naturalearthdata.com) (퍼블릭 도메인).
- 화면 아이콘: [IBM Carbon Icons](https://github.com/carbon-design-system/carbon) (Apache License 2.0). 글꼴: Outfit, Gothic A1 (SIL Open Font License 1.1).
- 그림: [Excalidraw](https://github.com/excalidraw/excalidraw)와 그 안의 글꼴, [AWS Architecture Icons](https://aws.amazon.com/architecture/icons/), [Simple Icons](https://simpleicons.org) (CC0 1.0).
- 항공사와 서비스의 이름 · 로고는 각 회사의 상표다. 무엇을 쓰는지 알리려고 넣었고, 제휴를 뜻하지 않는다.
