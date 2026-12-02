package com.smartdoorbell.gateway.repository;

import com.smartdoorbell.gateway.entity.CameraTuning;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface CameraTuningRepository extends JpaRepository<CameraTuning, Long> {
}
