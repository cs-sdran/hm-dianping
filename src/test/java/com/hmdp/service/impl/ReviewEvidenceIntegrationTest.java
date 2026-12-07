package com.hmdp.service.impl;

import com.hmdp.controller.AssistantReviewController;
import com.hmdp.dto.Result;
import com.hmdp.dto.ReviewEvidence;
import com.hmdp.dto.ReviewReference;
import com.hmdp.entity.Blog;
import com.hmdp.entity.BlogComments;
import com.hmdp.entity.Shop;
import com.hmdp.entity.Voucher;
import com.hmdp.entity.VoucherOrder;
import com.hmdp.interceptor.LoginInterceptor;
import com.hmdp.interceptor.RefreshTokenInterceptor;
import com.hmdp.mapper.BlogCommentsMapper;
import com.hmdp.mapper.BlogMapper;
import com.hmdp.mapper.ShopMapper;
import com.hmdp.mapper.VoucherMapper;
import com.hmdp.mapper.VoucherOrderMapper;
import com.hmdp.service.IReviewEvidenceService;
import com.hmdp.support.IsolatedRedis;
import com.hmdp.utils.RedisConstants;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Collectors;

import static com.hmdp.dto.ReviewEvidence.SourceType.BLOG;
import static com.hmdp.dto.ReviewEvidence.SourceType.COMMENT;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = ReviewEvidenceIntegrationTest.TestConfig.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = "debug=false")
@Transactional
class ReviewEvidenceIntegrationTest {

    @Configuration
    @EnableAutoConfiguration
    @MapperScan("com.hmdp.mapper")
    @Import(ReviewEvidenceServiceImpl.class)
    static class TestConfig {
        @Bean(destroyMethod = "close")
        IsolatedRedis reviewTestRedis() throws Exception {
            return new IsolatedRedis();
        }

        @Bean
        StringRedisTemplate stringRedisTemplate(IsolatedRedis reviewTestRedis) {
            return reviewTestRedis.template();
        }
    }

    @Autowired private IReviewEvidenceService reviews;
    @Autowired private ShopMapper shops;
    @Autowired private BlogMapper blogs;
    @Autowired private BlogCommentsMapper comments;
    @Autowired private VoucherMapper vouchers;
    @Autowired private VoucherOrderMapper orders;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private StringRedisTemplate redis;

    private final LocalDateTime publishedAt = LocalDateTime.of(2026, 12, 3, 9, 0);
    private long shopId;
    private long otherShopId;
    private long authorId;

    @BeforeEach
    void setUp() {
        shopId = insertShop();
        otherShopId = insertShop();
        authorId = jdbc.queryForObject("SELECT MIN(id) FROM tb_user", Long.class);
    }

    @Test
    void exportKeepsSourceIdsAndShopAndRejectsHiddenOrWrongShopReferences() {
        long blog = insertBlog(shopId);
        long otherBlog = insertBlog(otherShopId);
        long visible = insertComment(blog, 0, 0L);
        long hidden = insertComment(blog, 2, 0L);
        long pending = insertComment(blog, 1, 0L);
        long reply = insertComment(blog, 0, hidden);
        long other = insertComment(otherBlog, 0, 0L);

        List<ReviewEvidence> first = list(reviews.findPage(shopId, null, null, 1, false));
        assertEquals(1, first.size());
        assertEquals(BLOG, first.get(0).getSourceType());
        assertEquals(blog, first.get(0).getSourceId());
        assertNull(first.get(0).getText());
        assertEquals(64, first.get(0).getRevision().length());

        List<ReviewEvidence> second = list(reviews.findPage(shopId, BLOG, blog, 100, true));
        assertEquals(1, second.size());
        assertEquals(COMMENT, second.get(0).getSourceType());
        assertEquals(visible, second.get(0).getSourceId());
        assertEquals(blog, second.get(0).getBlogId());
        assertEquals(Boolean.FALSE, second.get(0).getVerifiedRedeemed());

        assertEquals(1, list(reviews.verifyReferences(Arrays.asList(reference(shopId, BLOG, blog),
                reference(shopId, COMMENT, other), reference(otherShopId, BLOG, blog), reference(shopId, COMMENT, hidden),
                reference(shopId, COMMENT, pending), reference(shopId, COMMENT, reply)))).size());

        jdbc.update("INSERT INTO tb_review_evidence_meta (source_type, source_id, hidden) VALUES ('BLOG', ?, TRUE)", blog);
        assertTrue(list(reviews.findPage(shopId, null, null, 100, true)).isEmpty());
        assertTrue(list(reviews.verifyReferences(Arrays.asList(reference(shopId, BLOG, blog),
                reference(shopId, COMMENT, visible)))).isEmpty());
    }

    @Test
    void verifiesRedemptionOnlyWithExplicitValidLinkAndTracksTextChanges() {
        long blog = insertBlog(shopId);
        long valid = insertComment(blog, 0, 0L);
        long wrongShop = insertComment(blog, 0, 0L);
        long paidOnly = insertComment(blog, 0, 0L);
        long paidAfterReview = insertComment(blog, 0, 0L);
        long validOrder = insertOrder(shopId, 3, publishedAt.minusHours(1));
        bind(valid, validOrder);
        bind(wrongShop, insertOrder(otherShopId, 3, publishedAt.minusHours(1)));
        bind(paidOnly, insertOrder(shopId, 2, null));
        bind(paidAfterReview, insertOrder(shopId, 3, publishedAt.plusHours(1)));

        List<ReviewEvidence> result = list(reviews.findPage(shopId, BLOG, blog, 100, true));
        assertEquals(Collections.singletonList(valid), result.stream().filter(ReviewEvidence::getVerifiedRedeemed)
                .map(ReviewEvidence::getSourceId).collect(Collectors.toList()));
        String oldRevision = result.get(0).getRevision();
        assertEquals(1, comments.updateById(new BlogComments().setId(valid).setContent("晚上很吵。")));
        ReviewEvidence edited = list(reviews.verifyReferences(Collections.singletonList(reference(shopId, COMMENT, valid)))).get(0);
        assertEquals("晚上很吵。", edited.getText());
        assertNotEquals(oldRevision, edited.getRevision());
    }

    @Test
    void authenticatedHttpContractMatchesPythonImportAndRecheck() throws Exception {
        long blog = insertBlog(shopId);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new AssistantReviewController(reviews))
                .addInterceptors(new RefreshTokenInterceptor(redis), new LoginInterceptor()).build();
        String base = "/internal/assistant/reviews";
        mvc.perform(get(base).param("shopId", String.valueOf(shopId))).andExpect(status().isUnauthorized());

        String token = "review-evidence-test-token";
        redis.opsForHash().put(RedisConstants.LOGIN_USER_KEY + token, "id", String.valueOf(authorId));
        mvc.perform(get(base + "/manifest").header("authorization", token).param("shopId", String.valueOf(shopId)))
                .andExpect(jsonPath("$.data[0].sourceId").value(blog))
                .andExpect(jsonPath("$.data[0].sourceType").value("BLOG"))
                .andExpect(jsonPath("$.data[0].text").doesNotExist());

        String body = "[{\"shopId\":" + shopId + ",\"sourceType\":\"BLOG\",\"sourceId\":" + blog + "}]";
        mvc.perform(post(base + "/verify").header("authorization", token).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(jsonPath("$.data[0].shopId").value(shopId))
                .andExpect(jsonPath("$.data[0].blogId").value(blog))
                .andExpect(jsonPath("$.data[0].createdAt").isString())
                .andExpect(jsonPath("$.data[0].verifiedRedeemed").value(false));
        redis.delete(RedisConstants.LOGIN_USER_KEY + token);
    }

    private long insertShop() {
        Shop record = new Shop().setTypeId(1L).setName("评价验收商家").setAddress("验收地址").setImages("")
                .setX(120D).setY(30D).setSold(0).setComments(0).setScore(0).setOpenHours("00:00-24:00");
        assertEquals(1, shops.insert(record));
        return record.getId();
    }

    private long insertBlog(long forShop) {
        Blog record = new Blog().setShopId(forShop).setUserId(authorId).setTitle("环境体验").setImages("")
                .setContent("<p>工作日下午很安静。</p>").setCreateTime(publishedAt);
        assertEquals(1, blogs.insert(record));
        return record.getId();
    }

    private long insertComment(long blogId, int status, long parentId) {
        BlogComments comment = new BlogComments().setBlogId(blogId).setUserId(authorId).setParentId(parentId)
                .setAnswerId(0L).setContent("下午适合聊天。 ").setStatus(status).setCreateTime(publishedAt);
        assertEquals(1, comments.insert(comment));
        return comment.getId();
    }

    private long insertOrder(long forShop, int status, LocalDateTime usedAt) {
        Voucher voucher = new Voucher().setShopId(forShop).setTitle("核销证据测试券")
                .setActualValue(3000L).setPayValue(2000L);
        assertEquals(1, vouchers.insert(voucher));
        long id = ThreadLocalRandom.current().nextLong(2_000_000_000_000L, 3_000_000_000_000L);
        assertEquals(1, orders.insert(new VoucherOrder().setId(id).setUserId(authorId).setVoucherId(voucher.getId())
                .setStatus(status).setUseTime(usedAt).setCreateTime(publishedAt.minusHours(2))));
        return id;
    }

    private void bind(long comment, long order) {
        jdbc.update("INSERT INTO tb_review_evidence_meta (source_type, source_id, verified_order_id) VALUES ('COMMENT', ?, ?)",
                comment, order);
    }

    private ReviewReference reference(long forShop, ReviewEvidence.SourceType type, long id) {
        ReviewReference ref = new ReviewReference();
        ref.setShopId(forShop);
        ref.setSourceType(type);
        ref.setSourceId(id);
        return ref;
    }

    @SuppressWarnings("unchecked")
    private List<ReviewEvidence> list(Result result) {
        assertTrue(result.getSuccess(), result.getErrorMsg());
        return (List<ReviewEvidence>) result.getData();
    }
}
