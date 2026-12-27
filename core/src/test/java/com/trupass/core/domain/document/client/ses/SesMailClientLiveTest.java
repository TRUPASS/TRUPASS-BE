package com.trupass.core.domain.document.client.ses;

import static org.assertj.core.api.Assertions.assertThat;

import com.trupass.core.domain.document.client.dto.MailClientReqDTO;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.core.io.ClassPathResource;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.sesv2.SesV2Client;

/**
 * Amazon SES로 메일 한 통을 실제로 보내는 수동 테스트. CI에서는 환경 변수가 없어서 건너뛴다. 자격 증명은 AWS SDK 기본 순서({@code
 * AWS_PROFILE} 등)로 찾는다. 실행 방법은 README "예약 확정 메일 SES"를 본다.
 *
 * <ul>
 *   <li>{@code TRUPASS_SES_LIVE_TO}: 받을 주소. 샌드박스 계정이면 SES에서 확인한 주소여야 한다
 *   <li>{@code TRUPASS_SES_LIVE_FROM}: 보내는 주소. SES에서 확인한 도메인이어야 한다
 *   <li>{@code TRUPASS_SES_LIVE_REGION}: 기본 {@code ap-northeast-2}
 * </ul>
 */
@EnabledIfEnvironmentVariable(named = "TRUPASS_SES_LIVE_TO", matches = ".+")
class SesMailClientLiveTest {

  @Test
  void 본문_그림과_첨부가_있는_한국어_메일을_보낸다() throws IOException {
    String region = System.getenv().getOrDefault("TRUPASS_SES_LIVE_REGION", "ap-northeast-2");
    try (var client =
        new SesMailClient(
            SesV2Client.builder().region(Region.of(region)).build(),
            System.getenv("TRUPASS_SES_LIVE_FROM"))) {
      var accepted =
          client.send(
              new MailClientReqDTO.Mail(
                  System.getenv("TRUPASS_SES_LIVE_TO"),
                  "[Trupass] 메일 발송 확인",
                  "한국어 본문과 첨부 파일이 그대로 보이면 정상이다.",
                  "<p><img src=\"cid:header\" width=\"600\" alt=\"\"></p>"
                      + "<p>로고 그림과 한국어 본문이 보이고, 첨부 파일이 하나면 정상이다.</p>",
                  List.of(
                      new MailClientReqDTO.InlineImage(
                          "header",
                          "header.jpg",
                          "image/jpeg",
                          new ClassPathResource("mail/header.jpg").getContentAsByteArray())),
                  List.of(
                      new MailClientReqDTO.Attachment(
                          "확인.txt",
                          "text/plain; charset=UTF-8",
                          "첨부 파일 내용".getBytes(StandardCharsets.UTF_8)))));

      // 받는 주소는 찍지 않는다.
      System.out.printf("[ses-live] accepted: messageId=%s%n", accepted.messageId());
      assertThat(accepted.messageId()).isNotBlank();
    }
  }
}
