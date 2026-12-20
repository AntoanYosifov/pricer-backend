package com.antdevrealm.pricer_backend.catalog.repository;

import com.antdevrealm.pricer_backend.catalog.entity.OutletEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
public interface OutletRepository extends JpaRepository<OutletEntity, UUID> {

    @Query("select o from OutletEntity o where o.retailer.id = :retailerId and o.isDefault = true")
    Optional<OutletEntity> findDefaultOf(UUID retailerId);
}
