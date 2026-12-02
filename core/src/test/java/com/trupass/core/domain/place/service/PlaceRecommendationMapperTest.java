package com.trupass.core.domain.place.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.trupass.core.domain.place.dto.PlaceResDTO;
import com.trupass.core.domain.place.entity.PlaceRecommendationItem;
import java.util.List;
import org.junit.jupiter.api.Test;

class PlaceRecommendationMapperTest {

  @Test
  void 지도_링크는_현지_이름과_도시_주소로_찾고_주소가_없으면_좌표로_찾는다() {
    assertThat(PlaceRecommendationMapper.mapUrl("サントリー美術館", "TYO", "赤坂9丁目7-4", 35.6663, 139.7310))
        .isEqualTo(
            "https://www.google.com/maps/search/?api=1&query="
                + "%E3%82%B5%E3%83%B3%E3%83%88%E3%83%AA%E3%83%BC%E7%BE%8E%E8%A1%93%E9%A4%A8"
                + "+%E6%9D%B1%E4%BA%AC+%E8%B5%A4%E5%9D%829%E4%B8%81%E7%9B%AE7-4");
    assertThat(PlaceRecommendationMapper.mapUrl("たましん美術館", "TYO", null, 35.7, 139.41))
        .isEqualTo("https://www.google.com/maps/search/?api=1&query=35.700000%2C139.410000");
  }

  @Test
  void 일본_밖_도시는_지도_링크에_도시_영문명을_붙인다() {
    assertThat(
            PlaceRecommendationMapper.mapUrl(
                "Cầu Rồng", "DAD", "Nguyễn Văn Linh", 16.0612, 108.2272))
        .isEqualTo(
            "https://www.google.com/maps/search/?api=1&query="
                + "C%E1%BA%A7u+R%E1%BB%93ng+Da+Nang+Nguy%E1%BB%85n+V%C4%83n+Linh");
    // 모르는 도시면 도시 이름 없이 찾는다
    assertThat(PlaceRecommendationMapper.mapUrl("Somewhere", "ZZZ", "Main St", 1.0, 2.0))
        .isEqualTo("https://www.google.com/maps/search/?api=1&query=Somewhere+Main+St");
  }

  @Test
  void 대표_사진은_원본이_있으면_원본을_쓰고_없으면_썸네일을_쓴다() {
    PlaceRecommendationItem item = item();
    item.changePhoto(
        "https://img.example/a.jpg", "https://search1.kakaocdn.net/a", "https://blog.example/a");
    PlaceResDTO.RecommendedPlace place = PlaceRecommendationMapper.toPlace(item, "TYO", List.of());
    assertThat(place.photoUrl()).isEqualTo("https://img.example/a.jpg");
    assertThat(place.photoThumbnailUrl()).isEqualTo("https://search1.kakaocdn.net/a");
    assertThat(place.photoPageUrl()).isEqualTo("https://blog.example/a");

    // 원본이 https가 아니어서 비워 두었으면 썸네일을 쓴다
    item.changePhoto(null, "https://search1.kakaocdn.net/b", null);
    place = PlaceRecommendationMapper.toPlace(item, "TYO", List.of());
    assertThat(place.photoUrl()).isEqualTo("https://search1.kakaocdn.net/b");
    assertThat(place.photoPageUrl()).isNull();

    // 사진이 없으면 모두 null
    place = PlaceRecommendationMapper.toPlace(item(), "TYO", List.of());
    assertThat(place.photoUrl()).isNull();
    assertThat(place.photoThumbnailUrl()).isNull();
    assertThat(place.photoPageUrl()).isNull();
  }

  @Test
  void 사진_출처는_저장한_사진이면_IMAGE_SEARCH이고_사진이_없으면_null이다() {
    PlaceRecommendationItem item = item();
    item.changePhoto(null, "https://search1.kakaocdn.net/b", null);
    PlaceResDTO.RecommendedPlace place = PlaceRecommendationMapper.toPlace(item, "TYO", List.of());
    assertThat(place.photoSource()).isEqualTo("IMAGE_SEARCH");
    assertThat(place.photoAuthor()).isNull();

    place = PlaceRecommendationMapper.toPlace(item(), "TYO", List.of());
    assertThat(place.photoSource()).isNull();
    assertThat(place.photoAuthor()).isNull();
  }

  @Test
  void 사진이_없는_장소에는_Google_Maps_사진을_응답에만_채운다() {
    PlaceRecommendationItem item = item();
    PlaceMapPhotoFinder.MapPhoto mapPhoto =
        new PlaceMapPhotoFinder.MapPhoto(
            "https://lh3.googleusercontent.com/place-photos/test=s480",
            "https://www.google.com/maps/place/?photo=test",
            "Test Author");

    PlaceResDTO.RecommendedPlace place =
        PlaceRecommendationMapper.toPlace(item, "TYO", List.of(), mapPhoto);

    assertThat(place.photoUrl())
        .isEqualTo("https://lh3.googleusercontent.com/place-photos/test=s480");
    assertThat(place.photoThumbnailUrl()).isNull();
    assertThat(place.photoPageUrl()).isEqualTo("https://www.google.com/maps/place/?photo=test");
    assertThat(place.photoSource()).isEqualTo("GOOGLE_MAPS");
    assertThat(place.photoAuthor()).isEqualTo("Test Author");
    // 저장한 항목에는 쓰지 않는다(Google 약관: 사진 정보는 저장하지 않는다)
    assertThat(item.getPhotoUrl()).isNull();
    assertThat(item.getPhotoThumbnailUrl()).isNull();
    assertThat(item.getPhotoPageUrl()).isNull();
  }

  @Test
  void Google_Maps_사진의_주소가_없으면_장소의_지도_링크를_출처로_건다() {
    PlaceResDTO.RecommendedPlace place =
        PlaceRecommendationMapper.toPlace(
            item(),
            "TYO",
            List.of(),
            new PlaceMapPhotoFinder.MapPhoto(
                "https://lh3.googleusercontent.com/place-photos/test=s480", null, null));

    assertThat(place.photoPageUrl()).isEqualTo(place.mapUrl());
    assertThat(place.photoSource()).isEqualTo("GOOGLE_MAPS");
    assertThat(place.photoAuthor()).isNull();
  }

  @Test
  void 저장한_사진이_있으면_Google_Maps_사진을_쓰지_않는다() {
    PlaceRecommendationItem item = item();
    item.changePhoto(
        "https://img.example/a.jpg", "https://search1.kakaocdn.net/a", "https://blog.example/a");

    PlaceResDTO.RecommendedPlace place =
        PlaceRecommendationMapper.toPlace(
            item,
            "TYO",
            List.of(),
            new PlaceMapPhotoFinder.MapPhoto(
                "https://lh3.googleusercontent.com/place-photos/test=s480", null, "Test Author"));

    assertThat(place.photoUrl()).isEqualTo("https://img.example/a.jpg");
    assertThat(place.photoThumbnailUrl()).isEqualTo("https://search1.kakaocdn.net/a");
    assertThat(place.photoPageUrl()).isEqualTo("https://blog.example/a");
    assertThat(place.photoSource()).isEqualTo("IMAGE_SEARCH");
    assertThat(place.photoAuthor()).isNull();
  }

  private static PlaceRecommendationItem item() {
    return new PlaceRecommendationItem(
        1L,
        "sight",
        1,
        1L,
        "r-1",
        "国立西洋美術館",
        "국립서양미술관",
        null,
        "미술관",
        "이유",
        null,
        "art_museum",
        35.7154,
        139.7758,
        437,
        null,
        null,
        List.of());
  }
}
