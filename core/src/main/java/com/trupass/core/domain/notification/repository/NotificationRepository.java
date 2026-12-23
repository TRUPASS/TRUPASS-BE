package com.trupass.core.domain.notification.repository;

import com.trupass.core.domain.notification.entity.Notification;
import java.time.Instant;
import java.util.List;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface NotificationRepository extends JpaRepository<Notification, Long> {

  List<Notification> findByUserIdAndIdLessThanOrderByIdDesc(Long userId, long before, Limit limit);

  long countByUserIdAndReadAtIsNull(Long userId);

  @Modifying
  @Query(
      "update Notification n set n.readAt = :now"
          + " where n.userId = :userId and n.id <= :upTo and n.readAt is null")
  int markRead(@Param("userId") Long userId, @Param("upTo") long upTo, @Param("now") Instant now);

  @Modifying
  @Query("delete from Notification n where n.userId = :userId")
  int deleteAllByUserId(@Param("userId") Long userId);
}
