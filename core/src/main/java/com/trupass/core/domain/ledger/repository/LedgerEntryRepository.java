package com.trupass.core.domain.ledger.repository;

import com.trupass.core.domain.ledger.entity.LedgerEntry;
import com.trupass.core.domain.ledger.entity.enums.LedgerAccount;
import com.trupass.core.domain.ledger.entity.enums.LedgerEntryType;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/** 원장 저장소. 넣기와 읽기만 연다(수정 · 삭제 메서드를 두지 않는다). */
public interface LedgerEntryRepository extends Repository<LedgerEntry, Long> {

  LedgerEntry save(LedgerEntry entry);

  Optional<LedgerEntry> findByEntryKey(String entryKey);

  /** 그 주문의 계정에 대변으로 들어간 금액에서 차변으로 나간 금액을 뺀 값. */
  @Query(
      "select coalesce(sum(case when e.creditAccount = :account then e.amount else -e.amount end),"
          + " 0) from LedgerEntry e where e.checkoutId = :checkoutId"
          + " and (e.creditAccount = :account or e.debitAccount = :account)")
  long creditBalance(@Param("checkoutId") Long checkoutId, @Param("account") LedgerAccount account);

  @Query(
      "select coalesce(sum(e.amount), 0) from LedgerEntry e"
          + " where e.checkoutId = :checkoutId and e.type = :type")
  long sumByType(@Param("checkoutId") Long checkoutId, @Param("type") LedgerEntryType type);

  /** 주문마다 그 종류의 합과 마지막 시각. */
  record TypeTotal(Long checkoutId, LedgerEntryType type, long amount, Instant lastAt) {}

  @Query(
      "select new com.trupass.core.domain.ledger.repository.LedgerEntryRepository$TypeTotal("
          + "e.checkoutId, e.type, sum(e.amount), max(e.occurredAt)) from LedgerEntry e"
          + " where e.checkoutId in :checkoutIds and e.type in :types group by e.checkoutId, e.type")
  List<TypeTotal> totals(
      @Param("checkoutIds") Collection<Long> checkoutIds,
      @Param("types") Collection<LedgerEntryType> types);
}
