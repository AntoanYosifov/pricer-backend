package com.antdevrealm.pricer_backend.catalog.repository;

import com.antdevrealm.pricer_backend.catalog.dto.ProductListingDto;
import com.antdevrealm.pricer_backend.catalog.entity.ProductEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface ProductRepository extends JpaRepository<ProductEntity, UUID> {

    @Query("""
            select new com.antdevrealm.pricer_backend.catalog.dto.ProductListingDto(
                p.slug, p.name, c.slug, p.unitType, rp.id, r.code, r.name, rp.url)
            from ProductEntity p
            join p.category c
            left join RetailerProductEntity rp on rp.product = p
            left join rp.retailer r
            order by p.slug, r.code, rp.externalId""")
    List<ProductListingDto> findAllListings();

    @Query("""
            select new com.antdevrealm.pricer_backend.catalog.dto.ProductListingDto(
                p.slug, p.name, c.slug, p.unitType, rp.id, r.code, r.name, rp.url)
            from ProductEntity p
            join p.category c
            left join RetailerProductEntity rp on rp.product = p
            left join rp.retailer r
            where p.slug = :slug
            order by r.code, rp.externalId""")
    List<ProductListingDto> findListingsBySlug(String slug);
}
