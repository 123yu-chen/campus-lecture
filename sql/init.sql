CREATE DATABASE IF NOT EXISTS campus_lecture
    DEFAULT CHARACTER SET utf8mb4
    DEFAULT COLLATE utf8mb4_unicode_ci;

USE campus_lecture;

CREATE TABLE IF NOT EXISTS activity (
    id BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '主键ID',
    title VARCHAR(128) NOT NULL COMMENT '讲座标题',
    speaker VARCHAR(64) NOT NULL COMMENT '主讲人',
    location VARCHAR(128) NOT NULL COMMENT '举办地点',
    total_quota INT NOT NULL COMMENT '总名额',
    remaining_quota INT NOT NULL COMMENT '剩余名额',
    register_start DATETIME NOT NULL COMMENT '报名开始时间',
    register_end DATETIME NOT NULL COMMENT '报名截止时间',
    start_time DATETIME NOT NULL COMMENT '讲座开始时间',
    end_time DATETIME NOT NULL COMMENT '讲座结束时间',
    duration_minutes INT NOT NULL DEFAULT 90 COMMENT '持续时长（分钟）',
    status TINYINT NOT NULL DEFAULT 1 COMMENT '状态：0未发布 1报名中 2进行中(已开始) 3已结束 4已取消',
    checkin_code VARCHAR(16) NULL COMMENT '现场6位动态签到码',
    checkin_code_expire_at DATETIME NULL COMMENT '动态签到码过期时间',
    version INT NOT NULL DEFAULT 0 COMMENT '乐观锁版本号',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='校园讲座活动表';

INSERT INTO activity (title, speaker, location, total_quota, remaining_quota, register_start, register_end, start_time, end_time, duration_minutes, status)
VALUES
('Java高并发与实习面试实战分享', '张明远 教授', '文渊楼 201 报告厅', 100, 100, '2026-12-30 09:00:00', '2027-01-05 18:00:00', '2027-01-06 14:30:00', '2027-01-06 16:00:00', 90, 1),
('大模型时代软件工程实践讲座', '李晓峰 高级工程师', '帕瓦罗蒂音乐厅', 200, 185, '2026-12-30 09:00:00', '2027-01-08 18:00:00', '2027-01-09 19:00:00', '2027-01-09 21:00:00', 120, 1);

CREATE TABLE IF NOT EXISTS student (
    id BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '主键ID',
    student_no VARCHAR(32) NOT NULL COMMENT '学号（唯一）',
    name VARCHAR(64) NOT NULL COMMENT '姓名',
    college VARCHAR(64) NOT NULL COMMENT '学院',
    major_class VARCHAR(64) NOT NULL COMMENT '专业班级',
    password_hash VARCHAR(128) NOT NULL COMMENT '加盐SHA-256密码哈希',
    credit_score INT NOT NULL DEFAULT 100 COMMENT '信用分（满分100，低于60限制报名）',
    no_show_count INT NOT NULL DEFAULT 0 COMMENT '累计爽约次数',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    UNIQUE KEY uk_student_no (student_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='学生信息表';

CREATE TABLE IF NOT EXISTS reservation (
    id BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '主键ID',
    activity_id BIGINT NOT NULL COMMENT '讲座ID',
    student_no VARCHAR(32) NOT NULL COMMENT '学号',
    status TINYINT NOT NULL DEFAULT 1 COMMENT '状态：1已预约 2已签到 3已取消 4超时释放',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '预约时间',
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    UNIQUE KEY uk_activity_student (activity_id, student_no),
    KEY idx_student_no (student_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='讲座预约记录表';

-- 预置学生账号（默认密码均为 123456，存库为加盐SHA-256哈希）
INSERT IGNORE INTO student (student_no, name, college, major_class, password_hash, credit_score, no_show_count)
VALUES
('2428424146', '王晨宇', '软件学院', '软件工程2024级Java3班', '11223344556677889900aabb$8a7f7b4f7572078562a0ea137e435d73efff4e9f665c59ccbae375fbe95a17de', 100, 0),
('2428424147', '测试同学', '软件学院', '软件工程2024级Java3班', '223344556677889900aabbcc$96d5e0bb738b0a17b909a1e153e25f3cf9c3aa2c6f16d6e23c3cfef982d0b44e', 100, 0);

CREATE TABLE IF NOT EXISTS waitlist_batch (
    id BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '主键ID',
    activity_id BIGINT NOT NULL COMMENT '讲座ID',
    batch_no BIGINT NOT NULL COMMENT '讲座内递增批次编号',
    opened_at DATETIME(3) NOT NULL COMMENT '批次窗口开启时间',
    closed_at DATETIME(3) NOT NULL COMMENT '批次窗口关闭时间',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    UNIQUE KEY uk_activity_batch (activity_id, batch_no),
    KEY idx_activity_closed (activity_id, closed_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='候补短时间窗口批次表';

CREATE TABLE IF NOT EXISTS waitlist (
    id BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '主键ID',
    activity_id BIGINT NOT NULL COMMENT '讲座ID',
    student_no VARCHAR(32) NOT NULL COMMENT '学号',
    batch_no BIGINT NOT NULL DEFAULT 1 COMMENT '候补批次编号',
    credit_score_snapshot INT NOT NULL DEFAULT 100 COMMENT '入队时信用分快照',
    random_order BIGINT NOT NULL DEFAULT 0 COMMENT '同批次同信用分持久化随机排序值',
    status TINYINT NOT NULL DEFAULT 0 COMMENT '状态：0排队中 1已自动转正 2主动取消候补 3资格失效已跳过',
    skip_reason VARCHAR(128) NULL COMMENT '转正跳过原因',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '入队时间',
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    KEY idx_activity_status_id (activity_id, status, id),
    KEY idx_waitlist_priority (activity_id, status, batch_no, credit_score_snapshot, random_order, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='讲座候补队列表';

CREATE TABLE IF NOT EXISTS admin_user (
    id BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '主键ID',
    username VARCHAR(64) NOT NULL COMMENT '管理员登录账号',
    password VARCHAR(128) NOT NULL COMMENT '登录密码（开发阶段明文，后续可升级BCrypt加密）',
    display_name VARCHAR(64) NOT NULL COMMENT '显示名称',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    UNIQUE KEY uk_username (username)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='管理员账号表';

-- 预置管理员账号：admin / admin123（存库为加盐SHA-256哈希）
INSERT IGNORE INTO admin_user (username, password, display_name)
VALUES ('admin', 'a1b2c3d4e5f60718293a4b5c$d6afb77a1a084d472bccfcedbd1cf4da8c48fb8ab43467a02da8708032eb10e9', '学院团委管理员');
