package com.trupass.core.domain.document.client.ses;

import com.trupass.core.domain.document.client.MailClient;
import com.trupass.core.domain.document.client.dto.MailClientReqDTO;
import com.trupass.core.domain.document.client.dto.MailClientResDTO;
import com.trupass.core.domain.document.exception.DocumentErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.sesv2.SesV2Client;
import software.amazon.awssdk.services.sesv2.model.Attachment;
import software.amazon.awssdk.services.sesv2.model.AttachmentContentDisposition;
import software.amazon.awssdk.services.sesv2.model.AttachmentContentTransferEncoding;
import software.amazon.awssdk.services.sesv2.model.BadRequestException;
import software.amazon.awssdk.services.sesv2.model.Content;
import software.amazon.awssdk.services.sesv2.model.MessageRejectedException;
import software.amazon.awssdk.services.sesv2.model.SendEmailRequest;

/**
 * Amazon SES(API v2). 보내는 주소는 {@code trupass.documents.mail.from}이고 SES에서 확인한 도메인이어야 한다.
 *
 * <p>메일 내용이나 받는 주소 때문에 거절되면 {@code DOCUMENT502_1}이다. 권한 · 도메인 확인 · 발송 한도 · 네트워크 문제는 고치거나 기다리면 풀리므로
 * {@code DOCUMENT503_1}이다. SES 오류 문구에는 받는 주소가 들어 있을 수 있어 로그에는 오류 종류와 요청 번호만 남긴다.
 */
public class SesMailClient implements MailClient, AutoCloseable {
  private static final Logger log = LoggerFactory.getLogger(SesMailClient.class);

  private final SesV2Client ses;
  private final String from;

  public SesMailClient(SesV2Client ses, String from) {
    this.ses = ses;
    this.from = from;
  }

  @Override
  public MailClientResDTO.Accepted send(MailClientReqDTO.Mail mail) {
    try {
      return new MailClientResDTO.Accepted(ses.sendEmail(request(mail)).messageId(), true);
    } catch (MessageRejectedException | BadRequestException e) {
      log.error("SES rejected the mail: {} requestId={}", name(e), e.requestId());
      throw new GeneralException(DocumentErrorCode.MAIL_REJECTED);
    } catch (SdkException e) {
      log.warn("SES is not available: {}", name(e));
      throw new GeneralException(DocumentErrorCode.MAIL_UNAVAILABLE);
    }
  }

  @Override
  public void close() {
    ses.close();
  }

  private SendEmailRequest request(MailClientReqDTO.Mail mail) {
    return SendEmailRequest.builder()
        .fromEmailAddress(from)
        .destination(d -> d.toAddresses(mail.to()))
        .content(c ->
            c.simple(m ->
                m.subject(utf8(mail.subject()))
                    .body(b -> b.text(utf8(mail.text())).html(utf8(mail.html())))
                    .attachments(attachments(mail))))
        .build();
  }

  private static List<Attachment> attachments(MailClientReqDTO.Mail mail) {
    return Stream.concat(
            mail.images().stream().map(SesMailClient::inline),
            mail.attachments().stream().map(SesMailClient::attachment))
        .toList();
  }

  private static Attachment inline(MailClientReqDTO.InlineImage image) {
    return Attachment.builder()
        .fileName(image.fileName())
        .contentType(image.contentType())
        .contentDisposition(AttachmentContentDisposition.INLINE)
        .contentId(image.contentId())
        .contentTransferEncoding(AttachmentContentTransferEncoding.BASE64)
        .rawContent(SdkBytes.fromByteArray(image.content()))
        .build();
  }

  private static Attachment attachment(MailClientReqDTO.Attachment attachment) {
    return Attachment.builder()
        .fileName(attachment.fileName())
        .contentType(attachment.contentType())
        .contentDisposition(AttachmentContentDisposition.ATTACHMENT)
        .contentTransferEncoding(AttachmentContentTransferEncoding.BASE64)
        .rawContent(SdkBytes.fromByteArray(attachment.content()))
        .build();
  }

  private static Content utf8(String data) {
    return Content.builder().data(data).charset(StandardCharsets.UTF_8.name()).build();
  }

  private static String name(Exception e) {
    return e.getClass().getSimpleName();
  }
}
