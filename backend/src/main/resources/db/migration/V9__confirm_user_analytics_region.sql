ALTER TABLE `user`
    ADD COLUMN confirmed_province_code VARCHAR(16) NULL,
    ADD COLUMN confirmed_city_code VARCHAR(16) NULL,
    ADD CONSTRAINT chk_user_confirmed_region CHECK (
        (confirmed_province_code IS NULL AND confirmed_city_code IS NULL)
        OR (confirmed_province_code IS NOT NULL AND confirmed_city_code IS NOT NULL
            AND confirmed_province_code REGEXP '^[0-9]{2}0000$'
            AND confirmed_city_code REGEXP '^[0-9]{6}$'
            AND LEFT(confirmed_province_code,2)=LEFT(confirmed_city_code,2))
    );
