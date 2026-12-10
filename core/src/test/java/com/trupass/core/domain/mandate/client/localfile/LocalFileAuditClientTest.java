package com.trupass.core.domain.mandate.client.localfile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.trupass.core.domain.mandate.client.dto.AuditClientReqDTO;
import com.trupass.core.domain.mandate.client.dto.AuditClientResDTO;
import com.trupass.core.domain.mandate.exception.MandateErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class LocalFileAuditClientTest {
  private static final JsonMapper MAPPER = JsonMapper.builder().build();
  private static final Instant SIGNED_AT = Instant.parse("2026-11-10T05:07:00Z");

  @TempDir Path dir;

  @Test
  void 한_건을_한_줄로_붙이고_그_줄의_위치와_원문_해시를_돌려준다() throws Exception {
    LocalFileAuditClient client = new LocalFileAuditClient(dir.resolve("audit"));
    byte[] first = "{\"signedPayload\":\"a\"}".getBytes(StandardCharsets.UTF_8);
    byte[] second = "{\"signedPayload\":\"두 번째\"}".getBytes(StandardCharsets.UTF_8);

    AuditClientResDTO.Stored a = client.appendMandate(mandate("msr_a", first));
    AuditClientResDTO.Stored b = client.appendMandate(mandate("msr_b", second));

    Path file = dir.resolve("audit/mandates.jsonl").toAbsolutePath().normalize();
    List<String> lines = Files.readAllLines(file);
    assertThat(lines).hasSize(2);
    assertThat(a.location()).isEqualTo(file + "#0");
    assertThat(b.location())
        .isEqualTo(file + "#" + (lines.get(0).getBytes(StandardCharsets.UTF_8).length + 1));
    assertThat(a.sha256()).isEqualTo(sha256(first));
    assertThat(b.sha256()).isEqualTo(sha256(second));

    // 위치에서 읽으면 그 기록이 나오고, 원문과 해시가 맞는다
    JsonNode record = MAPPER.readTree(lineAt(file, offsetOf(b)));
    assertThat(record.get("mandateId").asString()).isEqualTo("msr_b");
    assertThat(record.get("contentType").asString()).isEqualTo("application/json");
    assertThat(record.get("at").asString()).isEqualTo("2026-11-10T05:07:00Z");
    assertThat(record.get("sha256").asString()).isEqualTo(b.sha256());
    assertThat(Base64.getDecoder().decode(record.get("payload").asString())).isEqualTo(second);
  }

  @Test
  void 동시에_붙여도_줄이_섞이지_않는다() throws Exception {
    LocalFileAuditClient client = new LocalFileAuditClient(dir);
    ExecutorService pool = Executors.newFixedThreadPool(8);
    List<Future<AuditClientResDTO.Stored>> results = new ArrayList<>();
    for (int i = 0; i < 40; i++) {
      byte[] payload = ("{\"n\":" + i + "}").getBytes(StandardCharsets.UTF_8);
      String id = "msr_" + i;
      results.add(pool.submit(() -> client.appendMandate(mandate(id, payload))));
    }
    pool.shutdown();

    Path file = dir.resolve("mandates.jsonl").toAbsolutePath().normalize();
    for (Future<AuditClientResDTO.Stored> result : results) {
      AuditClientResDTO.Stored stored = result.get();
      JsonNode record = MAPPER.readTree(lineAt(file, offsetOf(stored)));
      assertThat(record.get("sha256").asString()).isEqualTo(stored.sha256());
    }
    assertThat(Files.readAllLines(file)).hasSize(40);
  }

  @Test
  void 영수증은_다른_파일에_붙인다() throws Exception {
    LocalFileAuditClient client = new LocalFileAuditClient(dir);

    client.appendReceipt(
        new AuditClientReqDTO.Receipt(
            "chk_1",
            "merchant",
            "application/json",
            "{}".getBytes(StandardCharsets.UTF_8),
            SIGNED_AT));

    assertThat(Files.readAllLines(dir.resolve("receipts.jsonl"))).hasSize(1);
    assertThat(dir.resolve("mandates.jsonl")).doesNotExist();
  }

  @Test
  void 앞선_실패가_남긴_꼬리를_잘라_내고_그_자리에_새_줄을_쓴다() throws Exception {
    LocalFileAuditClient client = new LocalFileAuditClient(dir);
    AuditClientResDTO.Stored a = client.appendMandate(mandate("msr_a", new byte[] {1}));
    Path file = dir.resolve("mandates.jsonl").toAbsolutePath().normalize();
    long completeEnd = Files.size(file);
    // 쓰다 만 기록. 청크(8KB)보다 길게 두어 여러 번 거슬러 읽는 경우도 본다.
    Files.writeString(
        file, "{\"mandateId\":\"msr_broken\"," + "x".repeat(20_000), StandardOpenOption.APPEND);

    AuditClientResDTO.Stored b = client.appendMandate(mandate("msr_b", new byte[] {2}));

    assertThat(offsetOf(b)).isEqualTo(completeEnd);
    List<String> lines = Files.readAllLines(file);
    assertThat(lines).hasSize(2);
    assertThat(MAPPER.readTree(lineAt(file, offsetOf(a))).get("mandateId").asString())
        .isEqualTo("msr_a");
    assertThat(MAPPER.readTree(lineAt(file, offsetOf(b))).get("mandateId").asString())
        .isEqualTo("msr_b");
  }

  @Test
  void 완전한_줄이_하나도_없는_꼬리는_모두_잘라_낸다() throws Exception {
    LocalFileAuditClient client = new LocalFileAuditClient(dir);
    Path file = dir.resolve("mandates.jsonl").toAbsolutePath().normalize();
    Files.writeString(file, "{\"mandateId\":\"msr_broken\"");

    AuditClientResDTO.Stored a = client.appendMandate(mandate("msr_a", new byte[] {1}));

    assertThat(offsetOf(a)).isZero();
    assertThat(Files.readAllLines(file)).hasSize(1);
  }

  @Test
  void 쓰지_못하면_MANDATE500_1이다() throws Exception {
    Path notDir = Files.writeString(dir.resolve("file"), "x");
    LocalFileAuditClient client = new LocalFileAuditClient(notDir);

    assertThatThrownBy(() -> client.appendMandate(mandate("msr_a", new byte[] {1})))
        .isInstanceOfSatisfying(
            GeneralException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(MandateErrorCode.AUDIT_WRITE_FAILED));
  }

  private static AuditClientReqDTO.Mandate mandate(String id, byte[] payload) {
    return new AuditClientReqDTO.Mandate(null, id, "application/json", payload, SIGNED_AT);
  }

  private static long offsetOf(AuditClientResDTO.Stored stored) {
    return Long.parseLong(stored.location().substring(stored.location().lastIndexOf('#') + 1));
  }

  private static String lineAt(Path file, long offset) throws Exception {
    try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "r")) {
      raf.seek(offset);
      return new String(
          raf.readLine().getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8);
    }
  }

  private static String sha256(byte[] payload) throws Exception {
    return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(payload));
  }
}
