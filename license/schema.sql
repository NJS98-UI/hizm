-- D1 schema for Seagull License Server
-- SQLite 方言，字段类型只用 INTEGER/TEXT/REAL（D1 不支持 ALTER COLUMN）
-- 时间一律 Unix 秒 INTEGER

-- 设备表（主表，按指纹 fp）
CREATE TABLE IF NOT EXISTS devices (
    fp TEXT PRIMARY KEY,                    -- 设备指纹，SHA-256 前 16 位大写 hex
    kind TEXT,                              -- 上次裁决的类型：trial/year/perm
    code TEXT,                              -- 当前绑定的激活码（试用时为空）
    status TEXT NOT NULL DEFAULT 'active',  -- active/expired/revoked
    activated_at INTEGER,                   -- 激活时间（Unix 秒）
    expires_at INTEGER NOT NULL DEFAULT 0,  -- 到期时间（Unix 秒，永久码 = 0）
    last_seen INTEGER,                      -- 最后在线时间（Unix 秒）
    rebinds_used INTEGER NOT NULL DEFAULT 0,-- 已用换绑次数（上限 2）
    app TEXT,                               -- 应用版本
    hw TEXT,                                -- 硬件信息
    notes TEXT,                             -- 管理员备注
    created_at INTEGER NOT NULL             -- 创建时间
);

-- 索引：按最后在线时间查询（管理端"谁离线了"）
CREATE INDEX IF NOT EXISTS idx_devices_last_seen ON devices(last_seen);
-- 索引：按状态筛选（管理端列表）
CREATE INDEX IF NOT EXISTS idx_devices_status ON devices(status);
-- 索引：按绑定指纹查询（管理端"这台设备"）
CREATE INDEX IF NOT EXISTS idx_devices_bound_fp ON devices(fp);

-- 激活码表
CREATE TABLE IF NOT EXISTS codes (
    code TEXT PRIMARY KEY,                  -- 12 位 Base32 码（不含连字符）
    kind TEXT NOT NULL,                     -- year/perm
    status TEXT NOT NULL DEFAULT 'issued',  -- issued/active/revoked
    bound_fp TEXT,                          -- 当前绑定的设备指纹（未绑定为空）
    issued_at INTEGER NOT NULL,             -- 发放时间
    expires_at INTEGER NOT NULL DEFAULT 0,  -- 到期时间（永久码 = 0）
    days INTEGER,                           -- 有效天数（年码 = 365，永久码为空）
    note TEXT,                              -- 发放备注（如"张三"）
    rebinds_used INTEGER NOT NULL DEFAULT 0 -- 该码已用换绑次数
);

-- 索引：按绑定指纹查询（管理端"这个码绑给谁了"）
CREATE INDEX IF NOT EXISTS idx_codes_bound_fp ON codes(bound_fp);
-- 索引：按状态筛选
CREATE INDEX IF NOT EXISTS idx_codes_status ON codes(status);

-- 事件表（每次公共调用一条，用于审计与排障）
CREATE TABLE IF NOT EXISTS events (
    id INTEGER PRIMARY KEY AUTOINCREMENT,   -- 自增 ID
    ts INTEGER NOT NULL,                    -- 事件时间（Unix 秒）
    endpoint TEXT NOT NULL,                 -- 端点名称：trial/activate/verify
    ip TEXT,                                -- 调用方 IP
    fp TEXT,                                -- 设备指纹
    code TEXT,                              -- 激活码（如果有）
    result TEXT NOT NULL,                   -- 结果：active/expired/revoked/error 等
    details TEXT                            -- 额外信息（JSON）
);

-- 索引：按时间查询（管理端"最近事件"）
CREATE INDEX IF NOT EXISTS idx_events_ts ON events(ts);
-- 索引：按设备指纹查询（管理端"这台设备的事件"）
CREATE INDEX IF NOT EXISTS idx_events_fp ON events(fp);

-- 应急码表
CREATE TABLE IF NOT EXISTS emg (
    emg_id TEXT PRIMARY KEY,                -- 应急码 ID（payload 里的 emgId 字段）
    payload_hash TEXT NOT NULL,             -- payload 的 SHA-256（不含签名，用于校验）
    kind TEXT NOT NULL,                     -- unbound72/boundTemp/boundPerm
    fp TEXT,                                -- 绑定的设备指纹（unbound72 为空）
    exp INTEGER NOT NULL DEFAULT 0,         -- 到期时间（Unix 秒，0 = 永久）
    status TEXT NOT NULL DEFAULT 'issued',  -- issued/used/revoked
    used_at INTEGER,                        -- 首次使用时间（Unix 秒）
    used_by TEXT,                           -- 首次使用的设备指纹
    created_at INTEGER NOT NULL             -- 创建时间
);

-- 索引：按状态筛选
CREATE INDEX IF NOT EXISTS idx_emg_status ON emg(status);

-- 管理端登录失败表（用于 IP 锁定）
CREATE TABLE IF NOT EXISTS admin_fails (
    ip TEXT NOT NULL,                       -- 失败 IP
    failed_at INTEGER NOT NULL,             -- 失败时间（Unix 秒）
    PRIMARY KEY (ip, failed_at)
);

-- 索引：按 IP 查询失败次数
CREATE INDEX IF NOT EXISTS idx_admin_fails_ip ON admin_fails(ip);

-- 限流表（按 IP + 端点 + 分钟窗口）
CREATE TABLE IF NOT EXISTS rl (
    key TEXT PRIMARY KEY,                   -- 限流键：ip:endpoint:minute
    window_start INTEGER NOT NULL,          -- 窗口起始时间（Unix 秒）
    count INTEGER NOT NULL DEFAULT 0        -- 窗口内调用次数
);

-- 索引：按窗口起始时间（用于清理过期记录）
CREATE INDEX IF NOT EXISTS idx_rl_window ON rl(window_start);

-- 配置表（键值对）
CREATE TABLE IF NOT EXISTS config (
    key TEXT PRIMARY KEY,                   -- 配置键
    value TEXT                              -- 配置值
);
