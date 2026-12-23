package com.trupass.core.domain.document.dto;

import com.trupass.core.domain.document.entity.enums.DocumentType;
import com.trupass.core.domain.document.entity.enums.MailStatus;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;

public final class DocumentResDTO {
  private DocumentResDTO() {}

  /**
   * 여행 문서함.
   *
   * @param documents 받을 수 있는 문서. 확인 중인 예약이면 빈 목록
   * @param mail 가장 최근에 요청한 메일. 보낸 적이 없으면 null
   */
  public record TripDocuments(List<TripDocument> documents, @Nullable TripMail mail) {}

  public record TripDocument(DocumentType type, String title, String fileName) {}

  /**
   * 메일 상태.
   *
   * @param sentAt 실제로 보낸 시각. SENT가 아니면 null
   */
  public record TripMail(MailStatus status, Instant requestedAt, @Nullable Instant sentAt) {}
}
