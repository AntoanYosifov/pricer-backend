package com.antdevrealm.pricer_backend.catalog.model;

/**
 * What "per unit" means for a product: €/kg, €/l or €/piece.
 * Constant names must match {@code ck_product_unit_type} in V1 exactly — stored as text.
 */
public enum UnitType {
    WEIGHT,
    VOLUME,
    PIECE
}
