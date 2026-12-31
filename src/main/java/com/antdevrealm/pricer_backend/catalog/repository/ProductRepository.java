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
     * One page of the products in the seed file, as slugs. It joins no listings: a limit on those rows could cut off some of a product's
     * stores. A product matches when every pattern is found; no pattern and an empty category mean all. The replaced
     * letters make "Käse" and the category "kaese" the same, so the patterns must spell them the same way.
     */
    @Query(nativeQuery = true, value = """
            select p.slug
            from product p
            join category c on c.id = p.category_id
            where p.removed_from_seed_at is null
                and replace(replace(replace(replace(lower(p.name || ' ' || p.slug || ' ' || c.slug),
                    'ä', 'ae'), 'ö', 'oe'), 'ü', 'ue'), 'ß', 'ss') like all (cast(:patterns as text[]))
                and (:category = '' or c.slug = :category)
            order by p.slug""")
    Page<String> findSlugs(String[] patterns, String category, Pageable pageable);

    @Query("""
            select new com.antdevrealm.pricer_backend.catalog.dto.ProductListingDto(
                p.slug, p.name, c.slug, p.unitType, p.priceIndexCode, rp.id, r.code, r.name, rp.url)
            from ProductEntity p
            join p.category c
            left join RetailerProductEntity rp on rp.product = p and rp.removedFromSeedAt is null
            left join rp.retailer r
            where p.slug in :slugs and p.removedFromSeedAt is null
            order by p.slug, r.code, rp.externalId""")
    List<ProductListingDto> findListings(Collection<String> slugs);

    /** Products in the seed file whose food group is none of the given ones. Products without a group are left out. */
    @Query("""
            select p.slug
            from ProductEntity p
            where p.removedFromSeedAt is null and p.priceIndexCode not in :priceIndexCodes
            order by p.slug""")
    List<String> findSlugsWithOtherPriceIndexCodes(Collection<String> priceIndexCodes);
}
