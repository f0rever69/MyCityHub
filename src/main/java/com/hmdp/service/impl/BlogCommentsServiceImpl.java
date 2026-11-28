package com.hmdp.service.impl;

import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.hmdp.dto.Result;
import com.hmdp.dto.UserDTO;
import com.hmdp.entity.Blog;
import com.hmdp.entity.BlogComments;
import com.hmdp.mapper.BlogCommentsMapper;
import com.hmdp.service.IBlogCommentsService;
import com.hmdp.service.IBlogService;
import com.hmdp.utils.SystemConstants;
import com.hmdp.utils.UserHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.annotation.Resource;

/**
 * <p>
 *  服务实现类
 * </p>
 *
 * @author 虎哥
 * @since 2021-12-22
 */
@Service
public class BlogCommentsServiceImpl extends ServiceImpl<BlogCommentsMapper, BlogComments> implements IBlogCommentsService {

    private static final int COMMENT_STATUS_NORMAL = 0;
    private static final int COMMENT_STATUS_DELETED = 2;
    private static final int MAX_CONTENT_LENGTH = 255;

    @Resource
    private IBlogService blogService;

    @Override
    @Transactional
    public Result saveComment(BlogComments comment) {
        UserDTO user = UserHolder.getUser();
        if (user == null) {
            return Result.fail("请先登录");
        }
        if (comment == null || comment.getBlogId() == null) {
            return Result.fail("笔记id不能为空");
        }

        String content = StrUtil.trim(comment.getContent());
        if (StrUtil.isBlank(content)) {
            return Result.fail("评论内容不能为空");
        }
        if (content.length() > MAX_CONTENT_LENGTH) {
            return Result.fail("评论内容不能超过255个字符");
        }

        Blog blog = blogService.getById(comment.getBlogId());
        if (blog == null) {
            return Result.fail("笔记不存在");
        }

        Long parentId = comment.getParentId() == null ? 0L : comment.getParentId();
        Long answerId = comment.getAnswerId() == null ? 0L : comment.getAnswerId();

        if (parentId > 0) {
            BlogComments parent = getById(parentId);
            if (parent == null
                    || !comment.getBlogId().equals(parent.getBlogId())
                    || !Integer.valueOf(COMMENT_STATUS_NORMAL).equals(parent.getStatus())) {
                return Result.fail("父评论不存在");
            }
            parentId = parent.getParentId() != null && parent.getParentId() > 0
                    ? parent.getParentId()
                    : parent.getId();
        }

        if (answerId > 0) {
            BlogComments answer = getById(answerId);
            if (answer == null
                    || !comment.getBlogId().equals(answer.getBlogId())
                    || !Integer.valueOf(COMMENT_STATUS_NORMAL).equals(answer.getStatus())) {
                return Result.fail("回复的评论不存在");
            }
            Long answerRootId = answer.getParentId() != null && answer.getParentId() > 0
                    ? answer.getParentId()
                    : answer.getId();
            if (parentId == 0) {
                parentId = answerRootId;
            } else if (!parentId.equals(answerRootId)) {
                return Result.fail("回复目标与父评论不一致");
            }
        } else if (parentId > 0) {
            answerId = parentId;
        }

        comment.setId(null);
        comment.setUserId(user.getId());
        comment.setParentId(parentId);
        comment.setAnswerId(answerId);
        comment.setContent(content);
        comment.setLiked(0);
        comment.setStatus(COMMENT_STATUS_NORMAL);
        if (!save(comment)) {
            return Result.fail("发表评论失败");
        }

        boolean updated = blogService.update()
                .setSql("comments = COALESCE(comments, 0) + 1")
                .eq("id", comment.getBlogId())
                .update();
        if (!updated) {
            throw new IllegalStateException("更新笔记评论数失败");
        }
        return Result.ok(comment.getId());
    }

    @Override
    public Result queryCommentsByBlogId(Long blogId, Integer current) {
        if (blogId == null) {
            return Result.fail("笔记id不能为空");
        }
        if (current == null || current < 1) {
            return Result.fail("页码必须大于0");
        }
        if (blogService.getById(blogId) == null) {
            return Result.fail("笔记不存在");
        }

        Page<BlogComments> page = query()
                .eq("blog_id", blogId)
                .eq("status", COMMENT_STATUS_NORMAL)
                .orderByAsc("create_time")
                .orderByAsc("id")
                .page(new Page<>(current, SystemConstants.MAX_PAGE_SIZE));
        return Result.ok(page.getRecords(), page.getTotal());
    }

    @Override
    public Result queryCommentById(Long id) {
        BlogComments comment = getById(id);
        if (comment == null || !Integer.valueOf(COMMENT_STATUS_NORMAL).equals(comment.getStatus())) {
            return Result.fail("评论不存在");
        }
        return Result.ok(comment);
    }

    @Override
    @Transactional
    public Result deleteComment(Long id) {
        UserDTO user = UserHolder.getUser();
        if (user == null) {
            return Result.fail("请先登录");
        }

        BlogComments comment = getById(id);
        if (comment == null) {
            return Result.fail("评论不存在");
        }
        if (!user.getId().equals(comment.getUserId())) {
            return Result.fail("只能删除自己的评论");
        }
        if (Integer.valueOf(COMMENT_STATUS_DELETED).equals(comment.getStatus())) {
            return Result.ok();
        }

        boolean updated = update()
                .set("status", COMMENT_STATUS_DELETED)
                .eq("id", id)
                .eq("status", COMMENT_STATUS_NORMAL)
                .update();
        if (!updated) {
            return Result.fail("评论删除失败");
        }

        blogService.update()
                .setSql("comments = GREATEST(COALESCE(comments, 0) - 1, 0)")
                .eq("id", comment.getBlogId())
                .update();
        return Result.ok();
    }
}
