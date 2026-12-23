package com.trupass.core.domain.ops.repository;

import com.trupass.core.domain.ops.entity.OpsAlert;
import java.time.Instant;
import java.util.Collection;
import java.util.Set;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

public interface OpsAlertRepository extends Repository<OpsAlert, String> {

  /** 그중 이미 알린 일. */
  @Query("select a.issueKey from OpsAlert a where a.issueKey in :keys")
  Set<String> findSent(@Param("keys") Collection<String> keys);

  @Modifying
  @Query(
      nativeQuery = true,
      value =
          "INSERT INTO ops_alerts (issue_key, sent_at) VALUES (:key, :now)"
              + " ON CONFLICT DO NOTHING")
  void markSent(@Param("key") String key, @Param("now") Instant now);
}
