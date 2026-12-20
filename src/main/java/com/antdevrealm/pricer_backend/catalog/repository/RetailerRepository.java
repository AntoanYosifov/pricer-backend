package com.antdevrealm.pricer_backend.catalog.repository;

import com.antdevrealm.pricer_backend.catalog.entity.RetailerEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
public interface RetailerRepository extends JpaRepository<RetailerEntity, UUID> {

    Optional<RetailerEntity> findByCode(String code);
}
