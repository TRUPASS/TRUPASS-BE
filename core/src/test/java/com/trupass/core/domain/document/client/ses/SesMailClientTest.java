package com.trupass.core.domain.document.client.ses;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.trupass.core.domain.document.client.dto.MailClientReqDTO;
import com.trupass.core.domain.document.client.dto.MailClientResDTO;
import com.trupass.core.domain.document.exception.DocumentErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.sesv2.SesV2Client;
import software.amazon.awssdk.services.sesv2.model.Attachment;
import software.amazon.awssdk.services.sesv2.model.AttachmentContentDisposition;
import software.amazon.awssdk.services.sesv2.model.BadRequestException;
import software.amazon.awssdk.services.sesv2.model.MailFromDomainNotVerifiedException;
import software.amazon.awssdk.services.sesv2.model.Message;
import software.amazon.awssdk.services.sesv2.model.MessageRejectedException;
import software.amazon.awssdk.services.sesv2.model.SendEmailRequest;
import software.amazon.awssdk.services.sesv2.model.SendEmailResponse;
import software.amazon.awssdk.services.sesv2.model.SesV2Exception;
import software.amazon.awssdk.services.sesv2.model.TooManyRequestsException;

class SesMailClientTest {
  private static final MailClientReqDTO.Mail MAIL =
      new MailClientReqDTO.Mail(
          "to@example.com",
          "제목",
          "본문",
          "<p>본문</p>",
          List.of(
              new MailClientReqDTO.InlineImage("logo", "logo.jpg", "image/jpeg", new byte[] {3})),
          List.of(new MailClientReqDTO.Attachment("a.pdf", "application/pdf", new byte[] {1, 2})));

  private final SesV2Client ses = mock(SesV2Client.class);
  private final SesMailClient client = new SesMailClient(ses, "Trupass <no-reply@example.com>");

  @Test
  void 제목과_본문은_UTF8로_그림은_본문_안에_문서는_첨부로_보낸다() {
    given(ses.sendEmail(any(SendEmailRequest.class)))
        .willReturn(SendEmailResponse.builder().messageId("m-1").build());

    MailClientResDTO.Accepted accepted = client.send(MAIL);

    assertThat(accepted).isEqualTo(new MailClientResDTO.Accepted("m-1", true));
    ArgumentCaptor<SendEmailRequest> request = ArgumentCaptor.forClass(SendEmailRequest.class);
    verify(ses).sendEmail(request.capture());
    assertThat(request.getValue().fromEmailAddress()).isEqualTo("Trupass <no-reply@example.com>");
    assertThat(request.getValue().destination().toAddresses()).containsExactly("to@example.com");
    Message message = request.getValue().content().simple();
    assertThat(message.subject().data()).isEqualTo("제목");
    assertThat(message.subject().charset()).isEqualTo("UTF-8");
    assertThat(message.body().text().data()).isEqualTo("본문");
    assertThat(message.body().html().data()).isEqualTo("<p>본문</p>");
    assertThat(message.attachments()).hasSize(2);
    Attachment image = message.attachments().getFirst();
    assertThat(image.contentId()).as("본문이 cid:logo로 가리킨다").isEqualTo("logo");
    assertThat(image.contentDisposition()).isEqualTo(AttachmentContentDisposition.INLINE);
    assertThat(image.contentType()).isEqualTo("image/jpeg");
    assertThat(image.rawContent().asByteArray()).containsExactly(3);
    Attachment attachment = message.attachments().getLast();
    assertThat(attachment.fileName()).isEqualTo("a.pdf");
    assertThat(attachment.contentType()).isEqualTo("application/pdf");
    assertThat(attachment.contentDisposition()).isEqualTo(AttachmentContentDisposition.ATTACHMENT);
    assertThat(attachment.rawContent().asByteArray()).containsExactly(1, 2);
  }

  @ParameterizedTest
  @MethodSource("rejected")
  void 메일_자체를_거절하면_다시_보내지_않을_오류다(SesV2Exception e) {
    given(ses.sendEmail(any(SendEmailRequest.class))).willThrow(e);

    assertThatThrownBy(() -> client.send(MAIL))
        .isInstanceOfSatisfying(
            GeneralException.class,
            g -> assertThat(g.getErrorCode()).isEqualTo(DocumentErrorCode.MAIL_REJECTED));
  }

  static List<SesV2Exception> rejected() {
    return List.of(
        (SesV2Exception) MessageRejectedException.builder().message("no").build(),
        (SesV2Exception) BadRequestException.builder().message("no").build());
  }

  @ParameterizedTest
  @MethodSource("unavailable")
  void 설정이나_한도나_네트워크_문제면_나중에_다시_보낼_오류다(RuntimeException e) {
    given(ses.sendEmail(any(SendEmailRequest.class))).willThrow(e);

    assertThatThrownBy(() -> client.send(MAIL))
        .isInstanceOfSatisfying(
            GeneralException.class,
            g -> assertThat(g.getErrorCode()).isEqualTo(DocumentErrorCode.MAIL_UNAVAILABLE));
  }

  static List<RuntimeException> unavailable() {
    return List.of(
        MailFromDomainNotVerifiedException.builder().message("no").build(),
        TooManyRequestsException.builder().message("no").build(),
        SesV2Exception.builder().statusCode(403).message("no").build(),
        SdkClientException.create("timeout"));
  }

  @Test
  void 메일을_문자열로_바꿔도_받는_주소와_내용이_나오지_않는다() {
    assertThat(MAIL.toString()).doesNotContain("to@example.com").doesNotContain("본문");
  }
}
