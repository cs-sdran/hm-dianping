(() => {
  const api = axios.create({ baseURL: util.commonURL, timeout: 95000 });
  const loginUrl = "/login.html?from=assistant";
  const formatTime = new Intl.DateTimeFormat("zh-CN", {
    timeZone: "Asia/Shanghai", month: "numeric", day: "numeric", hour: "2-digit", minute: "2-digit", hourCycle: "h23"
  });

  function beijingInputTime() {
    return new Date(Date.now() + 9 * 60 * 60 * 1000).toISOString().slice(0, 16);
  }

  function requestConfig(timeout) {
    const config = { headers: { authorization: sessionStorage.getItem("token") } };
    if (timeout) config.timeout = timeout;
    return config;
  }

  function newConversationId() {
    const random = crypto.getRandomValues(new Uint8Array(16));
    return Array.from(random, n => n.toString(16).padStart(2, "0")).join("");
  }

  function goToLogin() {
    sessionStorage.removeItem("token");
    location.replace(loginUrl);
  }

  const openingLabels = {
    OPEN: "预计营业", CLOSED: "预计不营业", TEMPORARILY_CLOSED: "临时停业", UNKNOWN: "营业状态待核实", NOT_FOUND: "商家不存在"
  };
  const openingSources = { MERCHANT_CONFIRMED: "商家确认", PUBLISHED_HOURS: "按公示时段推算", UNKNOWN: "来源待核实" };
  const couponLabels = {
    AVAILABLE: "可用", LISTED: "已上架", OFF_SHELF: "已下架", NOT_STARTED: "未开始",
    EXPIRED: "已过期", SOLD_OUT: "已售罄", UNKNOWN: "待核实", NO_ACTIVE_OFFER: "暂无适用套餐"
  };
  const reviewLabels = { SUPPORTED: "有支持评价", AGAINST: "有反对评价", CONFLICTING: "评价有分歧", INSUFFICIENT: "证据不足" };

  new Vue({
    el: "#assistant",
    data: {
      ready: false, loading: false, message: "", notice: "", turns: [], types: [],
      conversationId: "", storageKey: "", shops: [], total: 0, conditions: null, showFilters: false,
      locationLabel: "杭州示例位置",
      filters: { typeId: "", foodKeyword: "", arrival: beijingInputTime(), people: 2, budget: 80, radius: 2, x: 120.149993, y: 30.334229 }
    },
    computed: {
      conditionText() {
        const c = this.conditions;
        if (!c) return "";
        const type = this.types.find(item => Number(item.id) === c.typeId);
        const parts = [type ? type.name : "类别 " + c.typeId, c.radiusMeters / 1000 + " 公里内",
                       this.beijingLabel(c.arrivalTime) + " 到店"];
        if (c.foodKeyword) parts.push("想吃 " + c.foodKeyword);
        if (c.people != null) parts.push(c.people + " 人");
        if (c.budgetPerPersonCents != null) parts.push("人均预算 " + this.money(c.budgetPerPersonCents));
        return parts.join(" · ");
      }
    },
    created() {
      const batchId = new URLSearchParams(location.search).get("batch_id");
      if (batchId && HmdpAssistant.validId(batchId)) this.message = "帮我查一下领券批次 " + batchId + " 的结果";
      this.initialize();
    },
    methods: {
      async initialize() {
        if (!sessionStorage.getItem("token")) {
          goToLogin();
          return;
        }
        try {
          const { data: login } = await api.get("/user/me", requestConfig(5000));
          if (!login.success || !login.data || !login.data.id) {
            goToLogin();
            return;
          }
          this.storageKey = "hmdp-assistant-" + login.data.id;
          this.restoreSearch();
          this.ready = true;
          const { data: categories } = await api.get("/shop-type/list", requestConfig(5000));
          if (!categories.success || !Array.isArray(categories.data) || !categories.data.length) {
            this.notice = "暂无可选的商家类别。";
            return;
          }
          this.types = categories.data;
          const previous = this.conditions && this.types.find(type => Number(type.id) === this.conditions.typeId);
          this.filters.typeId = previous ? previous.id : this.types[0].id;
          if (this.conditions && !this.turns.length) this.addSearchReply();
        } catch (error) {
          this.showRequestError(error, "暂时无法加载找店页面，请刷新重试。");
        }
      },
      restoreSearch() {
        let saved;
        try {
          saved = JSON.parse(sessionStorage.getItem(this.storageKey));
        } catch (error) {
          saved = null;
        }
        this.conversationId = saved && /^[a-f0-9]{32}$/.test(saved.conversationId) ? saved.conversationId : newConversationId();
        if (saved && saved.conversationId === this.conversationId && Array.isArray(saved.shops) && saved.conditions) {
          this.shops = saved.shops;
          this.total = saved.total;
          this.conditions = saved.conditions;
          this.updateFilterDraft(saved.conditions);
        }
      },
      updateFilterDraft(conditions) {
        this.filters.typeId = conditions.typeId;
        this.filters.foodKeyword = conditions.foodKeyword || "";
        this.filters.radius = conditions.radiusMeters / 1000;
        this.filters.people = conditions.people == null ? this.filters.people : conditions.people;
        this.filters.budget = conditions.budgetPerPersonCents == null ? this.filters.budget : conditions.budgetPerPersonCents / 100;
        this.filters.x = conditions.x;
        this.filters.y = conditions.y;
        this.filters.arrival = new Date(new Date(conditions.arrivalTime).getTime() + 8 * 60 * 60 * 1000)
          .toISOString().slice(0, 16);
        if (conditions.x !== 120.149993 || conditions.y !== 30.334229) this.locationLabel = "已选位置";
      },
      searchContext() {
        const f = this.filters;
        const typeId = Number(f.typeId);
        const radiusMeters = Math.round(f.radius * 1000);
        const budgetPerPersonCents = Math.round(f.budget * 100);
        if (!Number.isInteger(typeId) || typeId <= 0 || !Number.isInteger(f.people) || f.people <= 0
            || !Number.isInteger(radiusMeters) || radiusMeters <= 0 || radiusMeters > 2147483647
            || f.budget === "" || !Number.isSafeInteger(budgetPerPersonCents) || budgetPerPersonCents < 0
            || !Number.isFinite(f.x) || Math.abs(f.x) > 180 || !Number.isFinite(f.y) || Math.abs(f.y) > 90
            || !/^\d{4}-\d\d-\d\dT\d\d:\d\d$/.test(f.arrival)) return null;
        const request = { typeId, x: f.x, y: f.y, radiusMeters, people: f.people, budgetPerPersonCents, arrivalTime: f.arrival + ":00+08:00" };
        const foodKeyword = f.foodKeyword.trim();
        if (foodKeyword && typeId === 1) request.foodKeyword = foodKeyword;
        return request;
      },
      startSearch() {
        const searchContext = this.searchContext();
        if (!searchContext) {
          this.notice = "请确认类别、位置、到店时间、人数和预算。";
          return;
        }
        this.showFilters = false;
        this.sendTurn("请按页面已确认的条件找店。", searchContext, "按当前条件找店");
      },
      sendMessage() {
        const text = this.message.trim();
        if (!text) return;
        this.message = "";
        this.ask(text);
      },
      ask(text) {
        if (/^附近(?:有(?:没有|什么|哪些))?好吃的(?:店|地方)?[吗么呢？?。！!]*$/.test(text)) {
          const food = this.types.find(type => type.name === "美食");
          if (food) this.filters.typeId = food.id;
          this.filters.foodKeyword = "";
        }
        this.sendTurn(text, this.searchContext());
      },
      async sendTurn(message, searchContext, displayedMessage = message) {
        if (!this.ready || this.loading) return;
        this.loading = true;
        this.notice = "";
        this.addMessage("user", displayedMessage);
        const request = { conversation_id: this.conversationId, message };
        if (searchContext) request.search_context = searchContext;
        try {
          const response = await api.post("/assistant/chat", request, requestConfig());
          const data = response.data;
          if (!data.success || !data.data || !data.data.result) {
            this.notice = data.errorMsg || "助手没有返回有效结果，请重试。";
            return;
          }
          this.applyResult(data.data.result, data.data.search_conditions);
        } catch (error) {
          this.showRequestError(error, "助手服务暂时不可用，请稍后重试。");
        } finally {
          this.loading = false;
        }
      },
      applyResult(result, conditions) {
        if (Array.isArray(result.shops)) {
          this.shops = result.shops;
          this.total = result.total;
          if (conditions) {
            this.conditions = conditions;
            this.updateFilterDraft(conditions);
            sessionStorage.setItem(this.storageKey, JSON.stringify({
              conversationId: this.conversationId, shops: this.shops, total: this.total, conditions
            }));
          }
          this.addSearchReply(result.message);
        } else if (result.shop) {
          const shop = result.shop;
          this.addMessage("assistant", "已核验 " + (shop.shopName || "指定商家") + " 的优惠。", { shop });
        } else if (Array.isArray(result.reviews)) {
          const summary = result.reviews.filter(review => review.dimension !== "general").map(review => {
            const shop = this.shops.find(candidate => candidate.id === review.shopId);
            return (shop ? shop.name : "商家 " + review.shopId) + "：" + (reviewLabels[review.evidenceStatus] || "待核实");
          }).join("；");
          this.addMessage("assistant", [summary, result.message].filter(Boolean).join("。"), {
            reviews: result.reviews, shopNames: Object.fromEntries(this.shops.map(shop => [shop.id, shop.name]))
          });
        } else {
          this.addMessage("assistant", result.message || "助手没有返回结果，请稍后重试。");
        }
      },
      addSearchReply(recommendation) {
        let text = this.shops.length
          ? "找到 " + this.total + " 家店。以下是这页商家的特点。"
          : "附近没有找到符合这些条件的店。可以换个到店时间或扩大搜索范围。";
        const budget = this.conditions?.budgetPerPersonCents;
        if (this.shops.length && Number.isFinite(budget) && !this.shops.some(shop => shop.withinBudget === true)) {
          const pricePending = this.shops.some(shop => shop.withinBudget == null);
          text = "暂未找到能确认在人均 " + this.money(budget) + " 以内的店。"
            + (pricePending ? "下方有些商家的价格还待核实。" : "下方是超出预算的候选。")
            + "可以在「找店设置」调高预算，或扩大搜索范围。";
        }
        if (recommendation) text = this.shops.length ? recommendation + "\n" + text : recommendation;
        this.addMessage("assistant", text, { shops: this.shops, conditionText: this.conditionText });
      },
      addMessage(role, text, details = {}) {
        this.turns.push({ role, text, ...details });
        this.$nextTick(() => {
          const list = this.$refs.messages;
          if (!list) return;
          if (details.shops && details.shops.length) {
            const reply = list.querySelector(".message:last-of-type");
            if (reply) list.scrollTop += reply.getBoundingClientRect().top - list.getBoundingClientRect().top - 12;
          } else {
            list.scrollTop = list.scrollHeight;
          }
        });
      },
      matchPrice(shop) {
        if (shop.offerEstimate) return this.money(shop.offerEstimate.perPersonCents) + "/人 · 套餐估算";
        if (shop.registeredAvgPriceCents != null || shop.avgPrice != null) {
          return this.money(shop.registeredAvgPriceCents, shop.avgPrice) + "/人 · 登记均价";
        }
        return "人均待核实";
      },
      shopHref(id) { return "/shop-detail.html?id=" + encodeURIComponent(id); },
      couponOffers(shop, coupon) {
        const ids = (coupon.offerIds || []).map(String);
        return (shop.offers || []).filter(offer => ids.includes(String(offer.offerId))).map(offer => offer.title).join("、");
      },
      showRequestError(error, fallback) {
        const response = error.response;
        if (response && response.status === 401) {
          goToLogin();
          return;
        }
        const message = response && response.data && response.data.errorMsg;
        const id = response && response.headers && response.headers["x-request-id"];
        this.notice = (error.code === "ECONNABORTED" ? "助手响应超时，请稍后重试。" : message || fallback)
          + (id ? " 请求编号 " + id : "");
      },
      locate() {
        if (!navigator.geolocation) {
          this.notice = "当前浏览器无法定位，请填写经纬度。";
          return;
        }
        navigator.geolocation.getCurrentPosition(({ coords }) => {
          this.filters.x = coords.longitude;
          this.filters.y = coords.latitude;
          this.locationLabel = "浏览器当前位置";
          this.notice = "";
        }, () => { this.notice = "未能定位，请填写经纬度或使用示例位置。"; }, { timeout: 8000 });
      },
      shopImage(images) {
        const url = typeof images === "string" ? images.split(",")[0].trim() : "";
        if (/^https?:\/\//i.test(url) || /^\/[^/\\]/.test(url)) return url;
        return url.startsWith("imgs/") ? "/" + url : "";
      },
      money(cents, yuan) {
        const amount = cents != null ? cents / 100 : yuan;
        return Number.isFinite(amount) ? "¥" + amount.toLocaleString("zh-CN", { maximumFractionDigits: 2 }) : "待核实";
      },
      distance(meters) {
        if (!Number.isFinite(meters)) return "";
        return meters < 1000 ? Math.round(meters) + " 米" : (meters / 1000).toFixed(1) + " 公里";
      },
      beijingLabel(value) {
        const date = new Date(value);
        return Number.isNaN(date.getTime()) ? "时间待核实" : formatTime.format(date);
      },
      openingText(status) { return openingLabels[status] || "营业状态待核实"; },
      openingSource(source) { return openingSources[source] || "来源待核实"; },
      couponText(status) { return couponLabels[status] || "待核实"; }
    }
  });
})();
