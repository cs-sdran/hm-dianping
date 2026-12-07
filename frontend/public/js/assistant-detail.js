const HmdpAssistant = (() => {
  const api = axios.create({ baseURL: util.commonURL, timeout: 95000 });
  const dimensions = { quiet: "安静程度", elevator: "电梯", parking: "停车", service: "服务", queue: "排队" };
  const status = { SUPPORTED: "有支持评价", AGAINST: "有反对评价", CONFLICTING: "评价有分歧",
                   INSUFFICIENT: "证据不足", UNAVAILABLE: "暂时无法核验" };
  const clock = new Intl.DateTimeFormat("zh-CN", { timeZone: "Asia/Shanghai", dateStyle: "short", timeStyle: "short" });
  const token = () => sessionStorage.getItem("token");
  async function request(method, url, data) {
    const login = token();
    if (!login) throw new Error("请先登录。");
    try {
      const response = await api({ method, url, data, headers: { authorization: login } });
      if (!response.data.success) {
        const error = new Error(response.data.errorMsg || "请求未成功。");
        error.business = true;
        throw error;
      }
      return response.data.data;
    } catch (error) {
      if (error.business || !error.isAxiosError && !error.config) throw error;
      if (error.response && error.response.status === 401) {
        const missing = new Error("登录已过期，请重新登录。");
        missing.unauthorized = true;
        throw missing;
      }
      throw new Error(error.response && error.response.data && error.response.data.errorMsg
        || (error.code === "ECONNABORTED" ? "请求超时，请稍后重试。" : "服务暂时不可用，请重试。"));
    }
  }
  const time = value => {
    const date = new Date(value);
    return value && Number.isFinite(date.getTime()) ? clock.format(date) : "待核实";
  };
  const money = cents => Number.isFinite(cents) ? "¥" + (cents / 100).toFixed(2) : "待核实";
  const validId = value => /^\d{1,19}$/.test(String(value)) && Number(value) > 0;
  const loginUrl = "/login.html?from=assistant";
  return { request, token, money, time, validId, dimensions, status, loginUrl };
})();

Vue.component("review-report-list", {
  props: { reports: Array, shopNames: { type: Object, default: () => ({}) } },
  methods: {
    time: HmdpAssistant.time,
    groups(report) {
      if (report.dimension === "general") return [{ name: "评价原文", rows: report.related }];
      return [{ name: "支持", rows: report.supporting }, { name: "反对", rows: report.conflicts }];
    },
    caption(report) {
      return report.evidenceStatus === "REVIEWED" ? "已核验的评价摘录" : HmdpAssistant.status[report.evidenceStatus] || "证据待核实";
    },
    dimension(report) {
      return report.dimension === "general" ? "顾客评价" : HmdpAssistant.dimensions[report.dimension] || report.dimension;
    },
    sourceLink(citation) {
      const query = new URLSearchParams({ id: citation.blogId, review_type: citation.sourceType,
        review_id: citation.sourceId, review_shop: citation.shopId });
      return "/blog-detail.html?" + query.toString() + "#review-source";
    }
  },
  template: `
    <div class="review-reports" v-if="reports && reports.length">
      <article v-for="report in reports" :key="report.shopId + '-' + report.dimension" class="detail-report">
        <h3>{{ shopNames[report.shopId] || '商家 ' + report.shopId }} · {{ dimension(report) }}</h3>
        <p>{{ caption(report) }}<span v-if="report.checkedAt"> · 核验于 {{ time(report.checkedAt) }}</span></p>
        <div v-for="group in groups(report)" :key="group.name" v-if="group.rows && group.rows.length" class="detail-evidence">
          <strong>{{ group.name }}</strong>
          <blockquote v-for="citation in group.rows" :key="citation.sourceType + '-' + citation.sourceId">
            <p>{{ citation.text }}</p>
            <a :href="sourceLink(citation)">{{ citation.sourceType === 'COMMENT' ? '查看评论原文' : '查看笔记原文' }}</a>
            <span v-if="citation.verifiedRedeemed"> · 已核销</span>
          </blockquote>
        </div>
      </article>
    </div>`
});

Vue.component("shop-review-panel", {
  props: ["shopId", "shopName"],
  data() {
    return { dimension: "quiet", question: "", second: "", reports: [], pending: false, error: "",
             options: HmdpAssistant.dimensions, login: HmdpAssistant.token(), loginUrl: HmdpAssistant.loginUrl };
  },
  computed: {
    names() { return { [this.shopId]: this.shopName }; }
  },
  methods: {
    async query() {
      if (this.pending) return;
      this.reports = [];
      this.error = "";
      if (!HmdpAssistant.validId(this.shopId)) return;
      if (this.second && (!HmdpAssistant.validId(this.second) || Number(this.second) === Number(this.shopId))) {
        this.error = "请输入另一家店的详情页编号。";
        return;
      }
      const shopIds = [Number(this.shopId)];
      if (this.second) shopIds.push(Number(this.second));
      this.pending = true;
      try {
        const result = await HmdpAssistant.request("post", "/assistant/reviews/compare",
          { shop_ids: shopIds, dimension: this.dimension, question: this.question.trim() || null });
        this.reports = result.reviews;
      } catch (error) {
        this.error = error.message;
        if (error.unauthorized) this.login = null;
      } finally {
        this.pending = false;
      }
    }
  },
  template: `
    <section class="detail-feature" aria-label="口碑问答">
      <h2>口碑问答</h2>
      <a v-if="!login" :href="loginUrl">登录后查询评价</a>
      <form v-else @submit.prevent="query" class="detail-form">
        <label>评价维度 <select v-model="dimension"><option v-for="(label, key) in options" :key="key" :value="key">{{ label }}</option></select></label>
        <label>对比商家编号（可选） <input v-model.trim="second" inputmode="numeric" placeholder="另一家详情链接里的 id"></label>
        <label>补充问题（可选） <input v-model="question" maxlength="200" placeholder="例如周末晚上吵吗？"></label>
        <button class="detail-button" :disabled="pending" type="submit">{{ pending ? '核验中…' : '查评价' }}</button>
      </form>
      <p v-if="error" class="detail-note" role="alert">{{ error }}</p>
      <review-report-list :reports="reports" :shop-names="names"></review-report-list>
    </section>`
});

Vue.component("assistant-review-source", {
  data() { return { key: null, source: null, error: "", loading: false }; },
  mounted() {
    const params = new URLSearchParams(location.search);
    const type = params.get("review_type"), id = params.get("review_id"), shop = params.get("review_shop");
    if (!["COMMENT", "BLOG"].includes(type) || !HmdpAssistant.validId(id) || !HmdpAssistant.validId(shop)) return;
    this.key = { sourceType: type, sourceId: Number(id), shopId: Number(shop) };
    this.load(params.get("id"));
  },
  methods: {
    async load(blogId) {
      this.loading = true;
      try {
        const rows = await HmdpAssistant.request("post", "/internal/assistant/reviews/verify", [this.key]);
        this.source = rows.find(row => String(row.blogId) === blogId && row.sourceId === this.key.sourceId
          && row.sourceType === this.key.sourceType && row.shopId === this.key.shopId) || null;
        if (!this.source) this.error = "这条引用已经不可见。";
      } catch (error) {
        this.error = error.message;
      } finally {
        this.loading = false;
        if (location.hash === "#review-source") this.$nextTick(() => this.$el.scrollIntoView());
      }
    }
  },
  template: `
    <section v-if="key" id="review-source" class="detail-feature">
      <h2>{{ key.sourceType === 'COMMENT' ? '引用的评论' : '引用的笔记' }}</h2>
      <p v-if="loading">正在核验原文…</p>
      <p v-else-if="source" class="detail-source-text">{{ source.text }}</p>
      <p v-else class="detail-note">{{ error }}</p>
    </section>`
});
