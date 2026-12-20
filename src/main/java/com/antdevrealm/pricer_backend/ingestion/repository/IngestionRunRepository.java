package com.antdevrealm.pricer_backend.ingestion.repository;

import com.antdevrealm.pricer_backend.ingestion.entity.IngestionRunEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.UUID;

@Repository
public interface IngestionRunRepository extends JpaRepository<IngestionRunEntity, UUID> {
}
