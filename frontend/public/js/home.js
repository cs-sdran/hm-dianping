const defaultShopType = 1;
const nearbyLocation = { x: 120.149993, y: 30.334229 };
const defaultCover = "/imgs/types/ms.png";
const defaultAvatar = "/imgs/icons/default-icon.png";

new Vue({
  el: "#app",
  data: {
    types: [],
    categoriesError: false,
    mode: "shops",
    categoryId: null,
    searchInput: "",
    keyword: "",
    items: [],
    page: 1,
    hasMore: true,
    loading: false,
    feedError: "",
    requestVersion: 0
  },
  computed: {
    feedTitle() {
      if (this.mode === "search") return "“" + this.keyword + "”的商家";
      if (this.mode === "notes") return "热门探店";
      if (this.mode === "nearby") return "附近商家";
      const category = this.types.find(type => type.id === this.categoryId);
      return category ? category.name + " · 商家" : "推荐商家";
    }
  },
  mounted() {
    this.loadCategories();
    this.restoreFeed();
    window.addEventListener("popstate", this.restoreFeed);
  },
  beforeDestroy() {
    window.removeEventListener("popstate", this.restoreFeed);
  },
  methods: {
    async loadCategories() {
      this.categoriesError = false;
      try {
        const { data } = await axios.get("/shop-type/list");
        this.types = Array.isArray(data) ? data : [];
      } catch {
        this.categoriesError = true;
      }
    },
    submitSearch() {
      const keyword = this.searchInput.trim();
      this.openFeed(keyword ? "search" : "shops", null, true, keyword);
    },
    feedHref(mode, categoryId, keyword = "") {
      const params = new URLSearchParams();
      if (mode === "notes" || mode === "nearby") params.set("view", mode);
      if (mode === "shops" && categoryId) params.set("type", categoryId);
      if (mode === "search") params.set("q", keyword);
      return params.size ? "/?" + params : "/";
    },
    openFeed(mode, categoryId = null, scrollToFeed = true, keyword = "") {
      const href = this.feedHref(mode, categoryId, keyword);
      if (href !== location.pathname + location.search) history.pushState(null, "", href);
      this.setFeed(mode, categoryId, keyword);
      this.$nextTick(() => {
        if (scrollToFeed) this.$refs.feed.scrollIntoView({ block: "start" });
        else window.scrollTo(0, 0);
      });
    },
    restoreFeed() {
      const params = new URLSearchParams(location.search);
      const keyword = (params.get("q") || "").trim().slice(0, 80);
      const view = params.get("view");
      const type = Number(params.get("type"));
      const categoryId = Number.isInteger(type) && type > 0 && type <= 2147483647 ? type : null;
      const mode = keyword ? "search" : (view === "notes" || view === "nearby" ? view : "shops");
      this.setFeed(mode, categoryId, keyword);
    },
    setFeed(mode, categoryId, keyword) {
      this.requestVersion += 1;
      this.mode = mode;
      this.categoryId = mode === "shops" ? categoryId : null;
      this.keyword = this.searchInput = keyword;
      this.items = [];
      this.page = 1;
      this.hasMore = true;
      this.loading = false;
      this.feedError = "";
      this.loadMore();
    },
    feedRequest() {
      const params = new URLSearchParams({ current: this.page });
      let path = "/shop/of/type";
      if (this.mode === "notes") {
        path = "/blog/hot";
      } else if (this.mode === "search") {
        path = "/shop/of/name";
        params.set("name", this.keyword);
      } else {
        params.set("typeId", this.categoryId || defaultShopType);
        if (this.mode === "nearby") {
          params.set("x", nearbyLocation.x);
          params.set("y", nearbyLocation.y);
        }
      }
      return path + "?" + params;
    },
    async loadMore() {
      if (this.loading || !this.hasMore) return;
      this.loading = true;
      this.feedError = "";
      const version = this.requestVersion;
      try {
        const { data } = await axios.get(this.feedRequest());
        if (version !== this.requestVersion) return;
        const pageItems = Array.isArray(data) ? data : [];
        this.items.push(...pageItems.map(item => ({ ...item, imageFailed: false, likePending: false })));
        const pageSize = this.mode === "notes" || this.mode === "search" ? 10 : 5;
        this.hasMore = pageItems.length === pageSize;
        this.page += 1;
      } catch {
        if (version === this.requestVersion) this.feedError = "暂时无法加载内容。";
      } finally {
        if (version === this.requestVersion) this.loading = false;
      }
    },
    categoryIcon(type) {
      return "/imgs/" + type.icon.replace(/^\/+/, "");
    },
    detailHref(kind, id) {
      return "/" + kind + "-detail.html?id=" + encodeURIComponent(id);
    },
    itemImage(item) {
      if (!item.imageFailed && item.images) {
        const source = item.images.split(",")[0].trim();
        if (source.startsWith("/imgs/") || /^https?:\/\//i.test(source)) return source;
      }
      const type = this.types.find(type => type.id === item.typeId);
      return type && type.icon ? this.categoryIcon(type) : defaultCover;
    },
    isPlaceholder(item) {
      return this.itemImage(item).startsWith("/imgs/types/");
    },
    replaceBrokenImage(item) {
      item.imageFailed = true;
    },
    replaceAvatar(event) {
      if (!event.currentTarget.src.endsWith(defaultAvatar)) event.currentTarget.src = defaultAvatar;
    },
    distanceText(meters) {
      return meters < 1000 ? Math.round(meters) + " 米" : (meters / 1000).toFixed(1) + " 公里";
    },
    async likeBlog(blog) {
      if (!sessionStorage.getItem("token")) {
        location.href = "/login.html";
        return;
      }
      blog.likePending = true;
      try {
        await axios.put("/blog/like/" + encodeURIComponent(blog.id));
        blog.liked = Math.max(0, (blog.liked || 0) + (blog.isLike ? -1 : 1));
        this.$set(blog, "isLike", !blog.isLike);
      } catch (error) {
        this.$message.error(typeof error === "string" ? error : "点赞失败，请稍后重试。");
      } finally {
        blog.likePending = false;
      }
    }
  }
});
