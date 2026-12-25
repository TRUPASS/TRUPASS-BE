package com.trupass.core.domain.ops.repository;

import com.trupass.core.domain.ops.entity.BackupStatus;
import java.util.List;
import org.springframework.data.repository.Repository;

public interface BackupStatusRepository extends Repository<BackupStatus, String> {

  List<BackupStatus> findAll();
}
