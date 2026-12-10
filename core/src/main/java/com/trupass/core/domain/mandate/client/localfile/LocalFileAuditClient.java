package com.trupass.core.domain.mandate.client.localfile;

import com.trupass.core.domain.mandate.client.AuditClient;
import com.trupass.core.domain.mandate.client.dto.AuditClientReqDTO;
import com.trupass.core.domain.mandate.client.dto.AuditClientResDTO;
import com.trupass.core.domain.mandate.exception.MandateErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

/**
 * 로컬 append-only 파일(JSON Lines) 보관소. 경로는 {@code trupass.audit.local-dir}. 지금 동작하는 감사 보관소는 이것뿐이라 운영도
 * 이 구현을 쓴다. S3 Object Lock 구현({@code s3})은 아직 없고, 고르면 감사 보관이 실패해 결제 권한을 등록할 수 없다.
 *
 * <p>한 건을 한 줄로 끝에 붙이고 디스크에 바로 쓴다(fsync). 원문은 base64로 넣는다. 돌려주는 위치는 {@code 파일 경로#그 줄이 시작하는 바이트
 * 위치}이고, 해시는 원문의 SHA-256(hex)이다. 쓰지 못하면 {@code MANDATE500_1}이다.
 */
public class LocalFileAuditClient implements AuditClient {
  private static final Logger log = LoggerFactory.getLogger(LocalFileAuditClient.class);
  private static final JsonMapper MAPPER = JsonMapper.builder().build();

  private final Path baseDir;

  public LocalFileAuditClient(Path baseDir) {
    this.baseDir = baseDir;
  }

  @Override
  public AuditClientResDTO.Stored appendMandate(AuditClientReqDTO.Mandate mandate) {
    Map<String, Object> record = new LinkedHashMap<>();
    record.put("mandateId", mandate.mandateId());
    record.put("checkoutId", mandate.checkoutId());
    return append(
        "mandates.jsonl", record, mandate.contentType(), mandate.payload(), mandate.signedAt());
  }

  @Override
  public AuditClientResDTO.Stored appendReceipt(AuditClientReqDTO.Receipt receipt) {
    Map<String, Object> record = new LinkedHashMap<>();
    record.put("checkoutId", receipt.checkoutId());
    record.put("merchantId", receipt.merchantId());
    return append(
        "receipts.jsonl", record, receipt.contentType(), receipt.payload(), receipt.issuedAt());
  }

  private AuditClientResDTO.Stored append(
      String fileName, Map<String, Object> record, String contentType, byte[] payload, Instant at) {
    String sha256 = sha256(payload);
    record.put("contentType", contentType);
    record.put("at", at.toString());
    record.put("sha256", sha256);
    record.put("payload", Base64.getEncoder().encodeToString(payload));
    byte[] line = (MAPPER.writeValueAsString(record) + "\n").getBytes(StandardCharsets.UTF_8);

    Path file = baseDir.resolve(fileName).toAbsolutePath().normalize();
    // FileLock은 다른 프로세스와의 동시 쓰기를, synchronized는 같은 JVM 안의 동시 쓰기를 막는다(같은 JVM에서 FileLock을 겹쳐 잡으면
    // 예외다).
    synchronized (this) {
      try {
        Files.createDirectories(file.getParent());
        try (FileChannel channel =
                FileChannel.open(
                    file,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE,
                    StandardOpenOption.APPEND);
            FileLock ignored = channel.lock()) {
          long offset = channel.size();
          ByteBuffer buffer = ByteBuffer.wrap(line);
          while (buffer.hasRemaining()) {
            channel.write(buffer);
          }
          channel.force(true);
          return new AuditClientResDTO.Stored(file + "#" + offset, sha256);
        }
      } catch (IOException e) {
        log.error("감사 기록을 파일에 쓰지 못했다. file={}", file, e);
        throw new GeneralException(MandateErrorCode.AUDIT_WRITE_FAILED, e);
      }
    }
  }

  private static String sha256(byte[] payload) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(payload));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
