-- 部署支持文章置顶的后端前执行。
ALTER TABLE blog_posts
    ADD COLUMN pinned BOOLEAN NOT NULL DEFAULT FALSE COMMENT '是否置顶';
