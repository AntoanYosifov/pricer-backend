package com.antdevrealm.pricer_backend.catalog.repository;

import com.antdevrealm.pricer_backend.catalog.dto.ListingDto;
import com.antdevrealm.pricer_backend.catalog.entity.RetailerProductEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface RetailerProductRepository extends JpaRepository<RetailerProductEntity, UUID> {

    @Query("""
            select new com.antdevrealm.pricer_backend.catalog.dto.ListingDto(rp.id, rp.externalId)
            from RetailerProductEntity rp
            where rp.retailer.id = :retailerId
            order by rp.externalId""")
    List<ListingDto> findListingsOf(UUID retailerId);
}
