-- 仅用于新建的独立开发库。金额单位为分，时间按北京时间保存。
SET NAMES utf8mb4;
CREATE TABLE tb_user (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    phone VARCHAR(11) NOT NULL,
    password VARCHAR(128) NOT NULL DEFAULT '',
    nick_name VARCHAR(32) NOT NULL DEFAULT '',
    icon VARCHAR(255) NOT NULL DEFAULT '',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_phone (phone)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE tb_product (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    name VARCHAR(128) NOT NULL,
    original_price INT UNSIGNED NOT NULL,
    status TINYINT NOT NULL DEFAULT 1 COMMENT '0 下架，1 上架',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    CHECK (status IN (0,1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE tb_seckill_activity (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    product_id BIGINT NOT NULL,
    title VARCHAR(128) NOT NULL,
    seckill_price INT UNSIGNED NOT NULL,
    initial_stock INT UNSIGNED NOT NULL,
    stock INT UNSIGNED NOT NULL,
    begin_time DATETIME NOT NULL,
    end_time DATETIME NOT NULL,
    status TINYINT NOT NULL DEFAULT 0 COMMENT '0 草稿，1 已发布，2 已关闭',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    KEY idx_product (product_id),
    CHECK (end_time > begin_time),
    CHECK (stock <= initial_stock),
    CHECK (status IN (0,1,2))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE tb_seckill_order (
    id BIGINT NOT NULL PRIMARY KEY COMMENT '应用生成的全局订单号',
    user_id BIGINT NOT NULL,
    activity_id BIGINT NOT NULL,
    product_id BIGINT NOT NULL,
    amount INT UNSIGNED NOT NULL,
    status TINYINT NOT NULL DEFAULT 1 COMMENT '1 待支付，2 已支付，4 已取消，5 创建失败',
    expire_time DATETIME NOT NULL,
    pay_time DATETIME NULL,
    cancel_time DATETIME NULL,
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    active_flag TINYINT GENERATED ALWAYS AS (CASE WHEN status IN (1, 2) THEN 1 ELSE NULL END) VIRTUAL,
    UNIQUE KEY uk_user_activity (user_id, activity_id, active_flag),
    KEY idx_status_expire_time (status, expire_time),
    CONSTRAINT chk_seckill_order_status CHECK (status IN (1,2,4,5))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
