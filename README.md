# 黑马点评 Agent 版

基于传统黑马点评课程项目的二次开发。在原有商家浏览、探店笔记、登录和优惠券秒杀的基础上，加入 **AI 找店、评价问答和优惠决策**。用户可以说「两个人，人均 80 元，想吃火锅」，查看附近店铺和套餐，再追问「第一家好停车吗」「哪张券更划算」。

![点评助手根据火锅需求展示候选商家、套餐、距离与预算](frontend/media/assistant-demo.png)

*点评助手界面，使用演示数据。*

## 首页预览

首页支持按商家名搜索、按分类浏览和查看探店笔记。手机端采用双列商家卡片，底部正中可以进入 AI 助手。

| 桌面端 | 手机端 |
| --- | --- |
| <img src="frontend/media/home-desktop.png" alt="黑马点评桌面首页，包含搜索、分类及商家推荐" width="720"> | <img src="frontend/media/home-mobile.png" alt="黑马点评手机首页，底部正中为 AI 助手入口" width="240"> |

## AI 助手能做什么

| 场景 | 实现 |
| --- | --- |
| 自然语言找店 | 从对话提取菜品、人数和预算，结合位置与到店时间查找商家。候选卡片展示距离、公示营业时间、登记人均或套餐估算。 |
| 基于评价回答 | 对候选商家做向量与关键词检索，引用可见的原文并提示证据不足。可追问停车、环境等细节。 |
| 核验优惠与比较套餐 | 查询商家营业状态和券活动。按套餐价格、优惠门槛、叠加规则和券包状态计算预计应付与合计现金支出，展示试算明细。 |
| 确认领券与重新报价 | 由用户在页面确认，Java 幂等处理领券批次并记录逐券结果。到账后复核报价，展示规则、价格或库存变化。 |

## 架构

```mermaid
flowchart LR
    UI["Vue 点评页面"] --> Nginx
    Nginx --> Java["Spring Boot"]
    Java -->|转发对话| Agent["FastAPI · LangGraph"]
    Agent -->|调用业务查询| Java
    Agent --> DeepSeek
    Agent --> Reviews["Milvus Lite · SQLite 全文索引"]
    Java --> MySQL
    Java --> Redis
    Java --> RabbitMQ
```

- **Java** 负责查店、营业与优惠核验、金额计算、领券和订单。沿用 Redis Lua 预扣与 RabbitMQ 异步下单，使用数据库事务、唯一约束和状态记录保障写入一致性。
- **Python** 负责意图提取、会话状态与工具编排。评价检索融合向量和关键词结果，引用前回查 Java 校验评价可见性和版本。
- **前端** 负责呈现对话、商家卡片、评价依据和报价，领券提交时附带请求编号以支持幂等重试。

| 路径 | 内容 |
| --- | --- |
| `src/main/java/com/hmdp/` | Java 后端、Assistant 接口和优惠交易逻辑 |
| `src/main/resources/db/` | 课程库结构、增量迁移和演示数据 |
| `assistant-agent/` | FastAPI、LangGraph、评价同步与检索 |
| `frontend/` | 点评页面、AI 助手及 Nginx 配置 |

## 本地启动

准备 JDK 17、Maven、MySQL 8、Redis、RabbitMQ、Python 3.11 或更新版本及 Nginx。下面的终端命令以 PowerShell 为例。

### 1. 初始化数据库

在仓库根目录启动 MySQL 客户端（使用有建表权限的本地账号），在 **空数据库** 中依次执行下列命令。基础课程库脚本含 `DROP TABLE`，已有库需按实际缺失的迁移增量升级。

```sql
CREATE DATABASE IF NOT EXISTS hmdp CHARACTER SET utf8mb4;
USE hmdp;
SET @previous_sql_mode = @@SESSION.sql_mode;
SET SESSION sql_mode = 'STRICT_TRANS_TABLES,NO_ENGINE_SUBSTITUTION';
SOURCE src/main/resources/db/hmdp.sql;
SET SESSION sql_mode = @previous_sql_mode;

SOURCE src/main/resources/db/migration/create_group_offer.sql;
SOURCE src/main/resources/db/migration/create_group_offer_item.sql;
SOURCE src/main/resources/db/migration/create_coupon_activity.sql;
SOURCE src/main/resources/db/migration/create_coupon_scope.sql;
SOURCE src/main/resources/db/migration/create_checkout_quote.sql;
SOURCE src/main/resources/db/migration/create_user_coupon.sql;
SOURCE src/main/resources/db/migration/create_coupon_claim.sql;
SOURCE src/main/resources/db/migration/20261016_voucher_order_unique.sql;
SOURCE src/main/resources/db/migration/20261020_follow_unique.sql;
SOURCE src/main/resources/db/migration/20261128_checkout_quote_optimality.sql;
SOURCE src/main/resources/db/migration/20261128_coupon_activity_discount_rate.sql;
SOURCE src/main/resources/db/migration/20261128_coupon_activity_exclusive_group.sql;
SOURCE src/main/resources/db/migration/20261203_group_offer_shop_status_index.sql;
SOURCE src/main/resources/db/migration/20261203_paid_voucher_checkout.sql;
SOURCE src/main/resources/db/migration/20261203_review_evidence.sql;
SOURCE src/main/resources/db/migration/20261203_shop_business_status.sql;

-- 可选，导入智能找店演示数据（商家、评价、套餐和券活动）。
SOURCE src/main/resources/db/seed_assistant_neighborhood_demo.sql;
```

### 2. 启动 Java 服务

启动 MySQL、Redis 和 RabbitMQ。复制配置模板，填写本地连接参数。Java 默认监听 `8081`。

```powershell
Copy-Item src/main/resources/application.example.yaml src/main/resources/application.yaml
$env:HMDP_ASSISTANT_INTERNAL_TOKEN = Read-Host "设置 Java 和 Python 共用的内部口令"
mvn spring-boot:run
```

### 3. 启动 Python 助手

新开一个 PowerShell 终端，从仓库根目录执行。输入与 Java 终端相同的内部口令。

```powershell
cd assistant-agent
python -m venv .venv
.\.venv\Scripts\python.exe -m pip install -r requirements.txt
$env:HMDP_ASSISTANT_INTERNAL_TOKEN = Read-Host "输入与 Java 相同的内部口令"
$env:DEEPSEEK_API_KEY = [System.Net.NetworkCredential]::new('', (Read-Host "输入 DeepSeek API Key" -AsSecureString)).Password
.\.venv\Scripts\python.exe -m uvicorn chat_api:app --host 127.0.0.1 --port 8091 --workers 1
```

体验评价问答前，在另一个终端的 `assistant-agent/` 中设置 `HMDP_TOKEN` 为本地点评登录后的 Token，再执行 `.\.venv\Scripts\python.exe review_index.py sync` 构建索引。首次运行需要下载 Embedding 模型，可用 `--watch 30` 持续同步评价。

### 4. 启动前端

按 [前端配置说明](frontend/README.md) 放置静态文件和配置 Nginx。打开首页，登录后点击底部的「AI 助手」。本地开发环境的验证码可在 **Java 终端**查看。

## 演示对话

1. 「两个人，人均 80，想吃火锅」—— 查看匹配店铺、营业时间和套餐。
2. 「第一家好停车吗」—— 查看该店评价依据。资料不足时页面会提示。
3. 「第一家有券吗」—— 核验在售优惠，选择套餐并试算。
4. 在页面确认领取免费券，再查看券包状态和重新报价。

项目基于黑马点评课程，用于后端与 Agent 工程实践。演示数据中的评论、优惠和价格仅用于演示。
