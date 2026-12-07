(() => {
  const { request, token, money, time, validId, loginUrl } = HmdpAssistant;
  const batches = { processing: "处理中", completed: "全部成功", partial: "部分成功", failed: "全部失败" };
  const items = { pending: "待处理", succeeded: "已到账", failed: "领取失败" };
  const changes = {
    QUOTE_EXPIRED: "旧报价已过期", PRICE_CHANGED: "套餐价格变化", RULE_CHANGED: "券规则已更新",
    COUPON_SOLD_OUT: "券已售罄", COUPON_UNAVAILABLE: "券暂不可用", COUPON_DISCOUNT_CHANGED: "抵扣金额变化",
    COUPON_PURCHASE_COMPLETED: "已购券可以使用", COUPON_ADDED: "新增可用抵扣", COUPON_ALREADY_CLAIMED: "已领过此券"
  };
  const newRequestId = () => Array.from(crypto.getRandomValues(new Uint8Array(16)), value =>
    value.toString(16).padStart(2, "0")).join("");
  const claimable = coupon => coupon.requires_claim === true && coupon.requires_purchase !== true;
  const batchPath = id => "/coupon-claim-batches/" + encodeURIComponent(id);
  const message = (code) => changes[code] || code;

  Vue.component("quote-details", {
    props: { quote: Object, couponNames: { type: Object, default: () => ({}) } },
    methods: { money, time, claimable },
    template: `
      <div v-if="quote">
        <dl class="detail-money-grid">
          <div><dt>套餐原价</dt><dd>{{ money(quote.original_amount_cents) }}</dd></div>
          <div><dt>订单应付</dt><dd>{{ money(quote.order_payable_cents) }}</dd></div>
          <div><dt>另购券费用</dt><dd>{{ money(quote.purchase_cost_cents) }}</dd></div>
          <div><dt>合计现金支出</dt><dd>{{ money(quote.total_cash_outlay_cents) }}</dd></div>
        </dl>
        <p class="detail-muted">有效至 {{ time(quote.expires_at) }}<span v-if="quote.optimality === 'heuristic'"> · 近似最优</span></p>
        <ul v-if="quote.coupon_breakdown && quote.coupon_breakdown.length" class="detail-list">
          <li v-for="coupon in quote.coupon_breakdown" :key="coupon.coupon_id">
            <strong>{{ couponNames[coupon.coupon_id] || '券 ' + coupon.coupon_id }}</strong>
            <span>抵扣 {{ money(coupon.discount_cents) }} · {{ coupon.requires_purchase ? '需另购 ' + money(coupon.purchase_cost_cents) : claimable(coupon) ? '待免费领取' : '券包可用' }}</span>
          </li>
        </ul>
      </div>`
  });

  Vue.component("quote-difference", {
    props: ["diff"],
    methods: {
      money, message,
      delta(value) { return (value > 0 ? "+" : "") + (Number.isFinite(value) ? (value / 100).toFixed(2) + " 元" : "待核实"); }
    },
    template: `
      <div v-if="diff" class="detail-diff">
        <h3>报价变化</h3>
        <p>订单应付 {{ money(diff.previous_quote.order_payable_cents) }} → {{ money(diff.new_quote.order_payable_cents) }}（{{ delta(diff.payable_delta_cents) }}）</p>
        <p>合计现金支出 {{ money(diff.previous_quote.total_cash_outlay_cents) }} → {{ money(diff.new_quote.total_cash_outlay_cents) }}（{{ delta(diff.total_cash_outlay_delta_cents) }}）</p>
        <ul v-if="diff.changes && diff.changes.length" class="detail-list">
          <li v-for="(change, index) in diff.changes" :key="index">
            {{ message(change.code) }}<span v-if="change.coupon_id != null"> · 券 {{ change.coupon_id }}</span>
            <span v-if="change.previous_discount_cents != null"> · 抵扣 {{ money(change.previous_discount_cents) }} → {{ money(change.new_discount_cents) }}</span>
          </li>
        </ul>
      </div>`
  });

  Vue.component("shop-checkout-panel", {
    props: ["shopId"],
    data() {
      return { login: token(), loginUrl, scope: "", offers: [], couponNames: {}, offerId: "", otherId: "", quantity: 1,
               results: [], selected: null, claim: null, batch: null, diff: null, busy: false, ready: false,
               timer: null, polls: 0, error: "", batchStatuses: batches, itemStatuses: items, mountedId: null };
    },
    watch: { shopId: { immediate: true, handler(id) { if (validId(id) && this.login && id !== this.mountedId) this.initialize(id); } } },
    beforeDestroy() { clearTimeout(this.timer); },
    computed: {
      hasOpenClaim() { return !!this.claim && (!this.batch || this.batch.status === "processing" || !this.diff); },
      claimCoupons() { return this.selected ? this.selected.coupon_breakdown.filter(claimable) : []; },
      finalQuote() { return this.diff && this.diff.new_quote; }
    },
    methods: {
      money, message,
      offerName(id) { const offer = this.offers.find(option => option.offerId === id); return offer ? offer.title : "套餐 " + id; },
      confirmHref(quote) { return "/checkout-confirm.html?" + new URLSearchParams({ quote_id: quote.quote_id, shop_id: this.shopId }); },
      assistantHref(id) { return "/assistant.html?batch_id=" + encodeURIComponent(id); },
      handle(error) {
        this.error = error.message;
        if (error.unauthorized) this.login = null;
      },
      async initialize(id) {
        this.mountedId = id;
        this.busy = true;
        try {
          const user = await request("get", "/user/me");
          this.scope = "hmdp-claim-" + user.id + "-" + id;
          try { this.claim = JSON.parse(localStorage.getItem(this.scope)); } catch (error) { this.claim = null; }
          if (this.claim && validId(this.claim.batch_id)) {
            try { await this.readBatch(); } catch (error) { this.handle(error); }
          }
          const rows = await request("post", "/internal/assistant/shops/verify",
            { shopIds: [Number(id)], arrivalTime: new Date().toISOString() });
          const snapshot = rows.find(row => row.shopId === Number(id));
          if (snapshot) {
            this.offers = snapshot.offers.filter(offer => offer.status === "ON_SALE");
            this.couponNames = Object.fromEntries(snapshot.coupons.filter(coupon => coupon.couponActivityId != null)
              .map(coupon => [coupon.couponActivityId, coupon.title]));
          }
          if (this.offers.length) this.offerId = this.offers[0].offerId;
          this.ready = true;
        } catch (error) { this.handle(error); } finally { this.busy = false; }
      },
      async preview() {
        if (this.busy || this.hasOpenClaim || !validId(this.offerId) || !Number.isInteger(this.quantity) || this.quantity < 1) return;
        if (this.otherId && this.offerId === this.otherId) { this.error = "请选择两个不同的套餐。"; return; }
        this.error = "";
        this.busy = true;
        this.selected = null;
        this.results = [];
        try {
          if (this.diff) {
            localStorage.removeItem(this.scope);
            this.claim = this.batch = this.diff = null;
          }
          const main = { offer_id: this.offerId, quantity: this.quantity };
          this.results = this.otherId ? await request("post", "/checkout/quotes/compare", [main, { offer_id: this.otherId, quantity: this.quantity }])
            : [{ offer_id: this.offerId, quote: await request("post", "/checkout/quotes", main) }];
          const first = this.results.find(row => row.quote);
          if (first) this.selected = first.quote;
        } catch (error) { this.handle(error); } finally { this.busy = false; }
      },
      saveClaim() { localStorage.setItem(this.scope, JSON.stringify(this.claim)); },
      async startClaim() {
        if (this.busy || this.hasOpenClaim || !this.claimCoupons.length) return;
        this.claim = { request_id: newRequestId(), quote_id: this.selected.quote_id,
          coupon_ids: this.claimCoupons.map(coupon => coupon.coupon_id), batch_id: null };
        this.batch = null;
        this.diff = null;
        this.polls = 0;
        try { this.saveClaim(); } catch (error) {
          this.claim = null;
          this.error = "浏览器无法保存领取请求，未提交领券。";
          return;
        }
        await this.submitClaim();
      },
      async submitClaim() {
        if (this.busy || !this.claim || this.claim.batch_id) return;
        this.busy = true;
        this.error = "";
        try {
          const { request_id, quote_id, coupon_ids } = this.claim;
          this.batch = await request("post", "/coupon-claim-batches", { request_id, quote_id, coupon_ids });
          this.claim.batch_id = this.batch.batch_id;
          this.saveClaim();
          await this.afterBatch();
        } catch (error) {
          this.handle(error);
          if (error.business && !this.claim.batch_id) {
            localStorage.removeItem(this.scope);
            this.claim = null;
          }
        } finally { this.busy = false; }
      },
      async readBatch() {
        this.batch = await request("get", batchPath(this.claim.batch_id));
        await this.afterBatch();
      },
      async afterBatch() {
        if (this.batch.status === "processing") {
          if (this.polls++ < 12) this.timer = setTimeout(() => this.refreshBatch(), 1200);
        } else if (!this.diff) {
          this.diff = await request("post", batchPath(this.claim.batch_id) + "/requote");
        }
      },
      async refreshBatch() {
        if (this.busy || !this.claim || !this.claim.batch_id) return;
        clearTimeout(this.timer);
        this.busy = true;
        this.error = "";
        try { await this.readBatch(); } catch (error) { this.handle(error); } finally { this.busy = false; }
      }
    },
    template: `
      <section class="detail-feature" aria-label="套餐与优惠">
        <h2>套餐与优惠</h2>
        <a v-if="!login" :href="loginUrl">登录后查看试算与领券</a>
        <template v-else>
          <p v-if="ready && !offers.length">暂无在售套餐。</p>
          <form v-if="offers.length" @submit.prevent="preview" class="detail-form">
            <label>套餐 <select v-model="offerId"><option v-for="offer in offers" :key="offer.offerId" :value="offer.offerId">{{ offer.title }} · {{ money(offer.priceCents) }}</option></select></label>
            <label>对比套餐（可选） <select v-model="otherId"><option value="">不对比</option><option v-for="offer in offers" :key="offer.offerId" :value="offer.offerId" :disabled="offerId === offer.offerId">{{ offer.title }}</option></select></label>
            <label>数量 <input v-model.number="quantity" type="number" min="1" max="2147483647" required></label>
            <button type="submit" class="detail-button" :disabled="busy || hasOpenClaim">试算</button>
          </form>
          <p v-if="busy" class="detail-muted" role="status">正在处理…</p>
          <p v-if="error" class="detail-note" role="alert">{{ error }}</p>
          <article v-for="(row, index) in results" :key="index" class="detail-report">
            <h3>{{ offerName(row.offer_id) }}</h3>
            <quote-details v-if="row.quote" :quote="row.quote" :coupon-names="couponNames"></quote-details>
            <p v-else>{{ row.error_message || '暂时无法试算。' }}</p>
            <button v-if="row.quote && results.length > 1" type="button" :disabled="hasOpenClaim || busy"
                    @click="selected = row.quote" class="detail-button secondary">{{ selected === row.quote ? '当前方案' : '选这个方案' }}</button>
          </article>
          <div v-if="selected && !hasOpenClaim && !finalQuote" class="detail-actions">
            <button v-if="claimCoupons.length" class="detail-button" :disabled="busy" @click="startClaim">确认领取 {{ claimCoupons.length }} 张券</button>
            <a v-else :href="confirmHref(selected)">去核验结算</a>
          </div>
          <div v-if="claim" class="detail-report">
            <h3>领券进度<span v-if="batch"> · 批次 {{ batch.batch_id }}</span></h3>
            <template v-if="batch">
              <p>{{ batchStatuses[batch.status] || batch.status }}</p>
              <ul class="detail-list">
                <li v-for="item in batch.items" :key="item.claim_item_id">
                  <strong>{{ couponNames[item.coupon_id] || '券 ' + item.coupon_id }}</strong>
                  <span>{{ itemStatuses[item.status] || item.status }}<span v-if="item.failure_code"> · {{ message(item.failure_code) }}</span></span>
                </li>
              </ul>
              <div class="detail-actions">
                <button type="button" class="detail-button secondary" :disabled="busy" @click="refreshBatch">刷新进度</button>
                <a :href="assistantHref(batch.batch_id)">问助手这批券</a>
              </div>
            </template>
            <template v-else>
              <p>正在确认这次请求是否已到达，可用同一个请求编号重试。</p>
              <button type="button" class="detail-button" :disabled="busy" @click="submitClaim">恢复该次领券</button>
            </template>
          </div>
          <div v-if="finalQuote" class="detail-report">
            <quote-difference :diff="diff"></quote-difference>
            <h3>按当前券包核验后的报价</h3>
            <quote-details :quote="finalQuote" :coupon-names="couponNames"></quote-details>
            <a :href="confirmHref(finalQuote)">去核验结算</a>
          </div>
        </template>
      </section>`
  });

  Vue.component("checkout-confirmation", {
    data() { return { login: token(), loginUrl, diff: null, busy: false, error: "", shopId: "", quoteId: "" }; },
    created() {
      const params = new URLSearchParams(location.search);
      this.quoteId = params.get("quote_id") || "";
      this.shopId = params.get("shop_id") || "";
      if (this.login) this.verify();
    },
    methods: {
      async verify() {
        this.diff = null;
        this.error = "";
        if (!/^[A-Za-z0-9_-]{1,64}$/.test(this.quoteId)) { this.error = "请从商家报价页进入。"; return; }
        this.busy = true;
        try {
          this.diff = await request("post", "/checkout/quotes/" + encodeURIComponent(this.quoteId) + "/verify");
        } catch (error) {
          this.error = error.message;
          if (error.unauthorized) this.login = null;
        } finally { this.busy = false; }
      },
      returnHref() { return validId(this.shopId) ? "/shop-detail.html?id=" + encodeURIComponent(this.shopId) : "/index.html"; }
    },
    template: `
      <section class="detail-feature">
        <h1>结算确认</h1>
        <p><a :href="returnHref()">返回商家</a></p>
        <a v-if="!login" :href="loginUrl">登录后核验报价</a>
        <p v-if="busy" role="status">正在按当前套餐和券包重新核验…</p>
        <p v-if="error" class="detail-note" role="alert">{{ error }}</p>
        <div v-if="diff">
          <h2>本次核验报价</h2>
          <quote-details :quote="diff.new_quote"></quote-details>
          <quote-difference :diff="diff"></quote-difference>
        </div>
        <button v-if="login" class="detail-button" type="button" :disabled="busy" @click="verify">重新核验</button>
      </section>`
  });
})();
