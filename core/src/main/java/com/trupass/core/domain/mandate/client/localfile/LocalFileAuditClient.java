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
 *
 * <p>쓰다가 실패하면 그 줄의 시작 위치까지 파일을 되돌린다. 되돌리기도 실패해 줄바꿈으로 끝나지 않는 꼬리가 남으면, 다음 기록이 그 꼬리를 먼저 잘라 내고 쓴다. 실패한
 * 기록은 호출한 쪽에 실패로 알렸으므로 잘라도 잃는 기록은 없고, 줄 단위로 읽어도 한 줄에 기록 두 개가 섞이지 않는다.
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
                    StandardOpenOption.READ,
                    StandardOpenOption.WRITE);
            FileLock ignored = channel.lock()) {
          long offset = endOfLastLine(channel, file);
          try {
            ByteBuffer buffer = ByteBuffer.wrap(line);
            while (buffer.hasRemaining()) {
              channel.write(buffer, offset + buffer.position());
            }
            channel.force(true);
          } catch (IOException e) {
            rollBack(channel, file, offset);
            throw e;
          }
          return new AuditClientResDTO.Stored(file + "#" + offset, sha256);
        }
      } catch (IOException e) {
        log.error("감사 기록을 파일에 쓰지 못했다. file={}", file, e);
        throw new GeneralException(MandateErrorCode.AUDIT_WRITE_FAILED, e);
      }
    }
  }

  /** 마지막 완전한 줄이 끝나는 위치. 파일이 줄바꿈으로 끝나지 않으면(앞선 실패가 남긴 꼬리) 마지막 줄바꿈 뒤를 잘라 내고 그 위치를 돌려준다. */
  private static long endOfLastLine(FileChannel channel, Path file) throws IOException {
    long size = channel.size();
    if (size == 0 || byteAt(channel, size - 1) == '\n') {
      return size;
    }
    long end = 0;
    ByteBuffer chunk = ByteBuffer.allocate(8192);
    for (long chunkEnd = size; chunkEnd > 0 && end == 0; ) {
      long chunkStart = Math.max(0, chunkEnd - chunk.capacity());
      chunk.clear().limit((int) (chunkEnd - chunkStart));
      while (chunk.hasRemaining()) {
        if (channel.read(chunk, chunkStart + chunk.position()) < 0) {
          throw new IOException("파일을 끝까지 읽지 못했다");
        }
      }
      for (int i = chunk.limit() - 1; i >= 0; i--) {
        if (chunk.get(i) == '\n') {
          end = chunkStart + i + 1;
          break;
        }
      }
      chunkEnd = chunkStart;
    }
    log.warn("감사 파일 끝에 완성되지 않은 기록이 있어 잘라 낸다. file={}, from={}, to={}", file, end, size);
    channel.truncate(end);
    channel.force(true);
    return end;
  }

  private static byte byteAt(FileChannel channel, long position) throws IOException {
    ByteBuffer one = ByteBuffer.allocate(1);
    if (channel.read(one, position) != 1) {
      throw new IOException("파일을 읽지 못했다");
    }
    return one.get(0);
  }

  /** 실패한 쓰기를 그 줄의 시작 위치까지 되돌린다. 되돌리지 못하면 다음 기록이 꼬리를 잘라 낸다. */
  private static void rollBack(FileChannel channel, Path file, long offset) {
    try {
      if (channel.size() > offset) {
        channel.truncate(offset);
        channel.force(true);
      }
    } catch (IOException e) {
      log.error("실패한 감사 기록을 되돌리지 못했다. 다음 기록이 잘라 낸다. file={}, offset={}", file, offset, e);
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
