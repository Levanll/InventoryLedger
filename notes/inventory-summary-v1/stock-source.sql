SELECT i.name, i.spec, i.unit, i.quantity, i.category_id AS categoryId,
       CASE WHEN i.expiry_enabled = 1 AND i.production_date IS NOT NULL
                      AND i.shelf_life_days IS NOT NULL
            THEN i.production_date + i.shelf_life_days * 86400000
            ELSE NULL END AS expiryAtEpochMillis
FROM item i
WHERE i.deleted_at IS NULL AND i.quantity > 0
ORDER BY i.id
