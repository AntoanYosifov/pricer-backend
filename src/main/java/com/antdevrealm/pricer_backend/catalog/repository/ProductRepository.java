package com.antdevrealm.pricer_backend.catalog.repository;

import com.antdevrealm.pricer_backend.catalog.dto.ProductListingDto;
import com.antdevrealm.pricer_backend.catalog.entity.ProductEntity;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

@Repository
public interface ProductRepository extends JpaRepository<ProductEntity, UUID> {

    /**
     * One page of products, as slugs. It joins no listings: a limit on those rows could cut off some of a product's
     * stores. An empty category means all; a backslash in the pattern makes the next character an ordinary one.
     */
    @Query("""
            select p.slug
            from ProductEntity p
            join p.category c
            where (lower(p.name) like lower(:pattern) escape '\\' or lower(p.slug) like lower(:pattern) escape '\\')
                and (:category = '' or c.slug = :category)
            order by p.slug""")
    Page<String> findSlugs(String pattern, String category, Pageable pageable);

    @Query("""
            select new com.antdevrealm.pricer_backend.catalog.dto.ProductListingDto(
                p.slug, p.name, c.slug, p.unitType, rp.id, r.code, r.name, rp.url)
            from ProductEntity p
            join p.category c
            left join RetailerProductEntity rp on rp.product = p
            left join rp.retailer r
            where p.slug in :slugs
            order by p.slug, r.code, rp.externalId""")
    List<ProductListingDto> findListings(Collection<String> slugs);
}
