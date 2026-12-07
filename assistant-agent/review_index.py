"""把 Java 的可见评价同步到 Milvus Lite 和本地关键词索引。"""

import argparse
import os
import re
import sqlite3
from threading import Lock
import time
from dataclasses import dataclass
from html.parser import HTMLParser
from pathlib import Path

from review_source import ReviewApi, ReviewEvidence, ReviewRef, ReviewSourceError


COLLECTION = "shop_review_chunks"
DEFAULT_INDEX_DIR = Path(__file__).resolve().parent / ".review-index"
DEFAULT_MODEL = "BAAI/bge-small-zh-v1.5"
QUERY_PREFIX = "为这个句子生成表示以用于检索相关文章："
TOKEN_RUNS = re.compile(r"[\u4e00-\u9fff]+|[a-z0-9]+")


class ReviewTextParser(HTMLParser):
    def __init__(self) -> None:
        """初始化正文片段列表，并记录当前是否处在需要跳过的 HTML 标签里。"""
        super().__init__()
        self.parts = []
        self.hidden_content = None

    def handle_starttag(self, tag, attrs) -> None:
        """遇到 HTML 开始标签时记录换行，或开始跳过脚本和样式内容。"""
        if tag in {"script", "style"}:
            self.hidden_content = tag
        elif tag in {"br", "p", "div", "li"}:
            self.parts.append("\n")

    def handle_endtag(self, tag) -> None:
        """遇到 HTML 结束标签时恢复正文采集，或补上段落换行。"""
        if tag == self.hidden_content:
            self.hidden_content = None
        elif tag in {"p", "div", "li"}:
            self.parts.append("\n")

    def handle_data(self, data) -> None:
        """收集 HTML 标签之间的正文，跳过脚本和样式中的文本。"""
        if self.hidden_content is None:
            self.parts.append(data)


def review_chunks(evidence: ReviewEvidence, max_chars: int = 240) -> list[str]:
    """清洗评价 HTML，整条保留评论，并尽量按标点切分过长的笔记。"""
    parser = ReviewTextParser()
    parser.feed(evidence.text)
    parser.close()
    plain = " ".join("".join(parser.parts).split())
    if not plain:
        return []
    if evidence.ref.source_type == "COMMENT":
        return [plain]

    chunks = []
    while len(plain) > max_chars:
        boundary = max(plain.rfind(mark, 0, max_chars) for mark in "。！？；.!? ")
        cut = boundary + 1 if boundary >= max_chars // 2 else max_chars
        chunks.append(plain[:cut].strip())
        plain = plain[cut:].strip()
    if plain:
        chunks.append(plain)
    return chunks


def keyword_tokens(text: str) -> list[str]:
    """把连续中文拆成相邻双字词，保留单字和字母数字串供关键词搜索。"""
    tokens = []
    for token in TOKEN_RUNS.findall(text.casefold()):
        if "\u4e00" <= token[0] <= "\u9fff" and len(token) > 1:
            tokens.extend(token[i:i + 2] for i in range(len(token) - 1))
        else:
            tokens.append(token)
    return tokens


class ReviewEmbeddings:
    def __init__(self, name: str = DEFAULT_MODEL) -> None:
        """在 CPU 上加载向量模型，并记录模型输出的向量维度。"""
        from sentence_transformers import SentenceTransformer

        self.name = name
        self.model = SentenceTransformer(name, device="cpu")
        self.dimension = self.model.get_embedding_dimension()
        self._encode_lock = Lock()

    def documents(self, texts: list[str]) -> list[list[float]]:
        """按输入顺序批量生成正文向量，并把结果转成普通 Python 列表。"""
        with self._encode_lock:
            return self.model.encode(texts, show_progress_bar=False).tolist()

    def query(self, question: str) -> list[float]:
        """给用户问题加上检索提示，再生成用于搜索的单个向量。"""
        with self._encode_lock:
            return self.model.encode(QUERY_PREFIX + question, show_progress_bar=False).tolist()


@dataclass(frozen=True)
class IndexedChunk:
    chunk_id: str
    ref: ReviewRef
    revision: str
    text: str


class ReviewIndex:
    def __init__(self, directory: Path, embeddings) -> None:
        """打开 SQLite 和 Milvus Lite，检查索引配置，再创建或加载向量集合。"""
        from pymilvus import DataType, MilvusClient

        directory.mkdir(parents=True, exist_ok=True)
        self.embeddings = embeddings
        self.db = sqlite3.connect(directory / "review_manifest.sqlite3")
        self.db.row_factory = sqlite3.Row
        self.db.executescript("""
            PRAGMA foreign_keys = ON;
            CREATE TABLE IF NOT EXISTS settings (name TEXT PRIMARY KEY, value TEXT NOT NULL);
            CREATE TABLE IF NOT EXISTS review_source (
                source_key TEXT PRIMARY KEY, shop_id INTEGER NOT NULL, revision TEXT NOT NULL
            );
            CREATE INDEX IF NOT EXISTS idx_review_source_shop ON review_source (shop_id);
            CREATE TABLE IF NOT EXISTS review_chunk (
                chunk_id TEXT PRIMARY KEY,
                source_key TEXT NOT NULL REFERENCES review_source (source_key) ON DELETE CASCADE,
                text TEXT NOT NULL
            );
            CREATE INDEX IF NOT EXISTS idx_review_chunk_source ON review_chunk (source_key);
            CREATE VIRTUAL TABLE IF NOT EXISTS review_terms USING fts5(chunk_id UNINDEXED, shop_id UNINDEXED, tokens);
        """)
        self.milvus = None
        try:
            self.milvus = MilvusClient(str((directory / "reviews.db").resolve()), timeout=10,
                                       grpc_options={"grpc.enable_http_proxy": 0})
            signature = f"{embeddings.name}:{embeddings.dimension}:chunks-v1"
            config = self.db.execute("SELECT value FROM settings WHERE name = 'embedding'").fetchone()
            has_collection = self.milvus.has_collection(COLLECTION)
            if (config is not None and config["value"] != signature) or (config is None and has_collection):
                raise ValueError("索引模型或切分配置不匹配，请使用新的索引目录")
            if not has_collection and self.db.execute("SELECT 1 FROM review_source LIMIT 1").fetchone() is not None:
                raise ValueError("原有索引目录缺少向量库，请使用新的索引目录重新导入")
            with self.db:
                self.db.execute("INSERT OR IGNORE INTO settings VALUES ('embedding', ?)", (signature,))
            if not has_collection:
                self._create_collection(DataType)
            self.milvus.load_collection(COLLECTION)
        except Exception:
            self.close()
            raise

    def _create_collection(self, data_type) -> None:
        """定义 Milvus 的片段主键、来源字段和向量字段，并创建余弦相似度索引。"""
        schema = self.milvus.create_schema(auto_id=False, enable_dynamic_field=False)
        schema.add_field("id", data_type.VARCHAR, is_primary=True, max_length=64)
        schema.add_field("source_key", data_type.VARCHAR, max_length=48)
        schema.add_field("source_type", data_type.VARCHAR, max_length=8)
        for name in ("source_id", "blog_id", "shop_id"):
            schema.add_field(name, data_type.INT64)
        schema.add_field("text", data_type.VARCHAR, max_length=4096)
        schema.add_field("created_at", data_type.VARCHAR, max_length=64)
        schema.add_field("verified_redeemed", data_type.BOOL)
        schema.add_field("revision", data_type.VARCHAR, max_length=64)
        schema.add_field("embedding", data_type.FLOAT_VECTOR, dim=self.embeddings.dimension)
        params = self.milvus.prepare_index_params()
        params.add_index(field_name="embedding", index_type="FLAT", metric_type="COSINE")
        self.milvus.create_collection(COLLECTION, schema=schema, index_params=params, consistency_level="Strong")

    def __enter__(self) -> "ReviewIndex":
        """进入 with 代码块时，把当前索引对象交给 as 后面的变量。"""
        return self

    def __exit__(self, *exc_info) -> None:
        """退出 with 代码块时调用 close 释放本地索引连接。"""
        self.close()

    def close(self) -> None:
        """关闭 SQLite 连接以及已经打开的 Milvus 客户端。"""
        self.db.close()
        if self.milvus is not None:
            self.milvus.close()

    def indexed_revisions(self, shop_id: int | None) -> dict[ReviewRef, str]:
        """读取指定商家或全部商家的本地索引版本，供同步时对比。"""
        rows = self.db.execute("SELECT * FROM review_source") if shop_id is None else self.db.execute(
            "SELECT * FROM review_source WHERE shop_id = ?", (shop_id,))
        return {ReviewRef.from_key(row["source_key"], row["shop_id"]): row["revision"] for row in rows}

    def _vector_ids(self, ref: ReviewRef) -> set[str]:
        """找出 Milvus 里属于同一条原文的全部片段 ID。"""
        rows = self.milvus.query(COLLECTION, filter=f'source_key == "{ref.key}"', output_fields=["id"])
        return {row["id"] for row in rows}

    def replace(self, evidence: ReviewEvidence) -> None:
        """重新切分并向量化一条评价，更新两份索引并清掉多余的旧片段。"""
        ref = evidence.ref
        chunks = review_chunks(evidence)
        vectors = self.embeddings.documents(chunks) if chunks else []
        rows = [{"id": f"{ref.key}:{index}", "source_key": ref.key, "source_type": ref.source_type,
                 "source_id": ref.source_id, "blog_id": evidence.blog_id, "shop_id": ref.shop_id,
                 "text": text, "created_at": evidence.created_at, "verified_redeemed": evidence.verified_redeemed,
                 "revision": evidence.revision, "embedding": vector}
                for index, (text, vector) in enumerate(zip(chunks, vectors, strict=True))]
        old_ids = self._vector_ids(ref)
        if rows:
            self.milvus.upsert(COLLECTION, data=rows)
        self._delete_vectors(old_ids - {row["id"] for row in rows})
        # 只在向量库写入成功后提交清单。中断重试时仍用同一组 chunk_id。
        with self.db:
            self._delete_local(ref.key)
            self.db.execute("INSERT INTO review_source VALUES (?, ?, ?)", (ref.key, ref.shop_id, evidence.revision))
            self.db.executemany("INSERT INTO review_chunk VALUES (?, ?, ?)",
                                [(row["id"], ref.key, row["text"]) for row in rows])
            self.db.executemany("INSERT INTO review_terms (chunk_id, shop_id, tokens) VALUES (?, ?, ?)",
                                [(row["id"], ref.shop_id, " ".join(keyword_tokens(row["text"]))) for row in rows])

    def remove(self, ref: ReviewRef) -> None:
        """从 Milvus 和 SQLite 移除指定评价的索引记录。"""
        self._delete_vectors(self._vector_ids(ref))
        with self.db:
            self._delete_local(ref.key)

    def _delete_vectors(self, ids: set[str]) -> None:
        """根据片段 ID 批量删除 Milvus 里的向量记录。"""
        if ids:
            self.milvus.delete(COLLECTION, ids=sorted(ids))

    def _delete_local(self, key: str) -> None:
        """清理 SQLite 的关键词和原文版本，由外键一并删除关联片段。"""
        self.db.execute("DELETE FROM review_terms WHERE chunk_id IN (SELECT chunk_id FROM review_chunk WHERE source_key = ?)", (key,))
        self.db.execute("DELETE FROM review_source WHERE source_key = ?", (key,))

    def dense_hits(self, shop_id: int, vector: list[float], limit: int) -> list[str]:
        """按商家做向量搜索，只返回与 SQLite 记录版本一致的片段 ID。"""
        hits = self.milvus.search(COLLECTION, data=[vector], anns_field="embedding", filter=f"shop_id == {int(shop_id)}",
                                  limit=limit, output_fields=["revision"])[0]
        indexed = self.chunks([hit["id"] for hit in hits])
        return [hit["id"] for hit in hits if hit["id"] in indexed
                and hit["entity"]["revision"] == indexed[hit["id"]].revision]

    def keyword_hits(self, shop_id: int, text: str, limit: int) -> list[str]:
        """在指定商家的评价里做关键词搜索，按 BM25 排序返回片段 ID。"""
        terms = list(dict.fromkeys(keyword_tokens(text)))
        if not terms:
            return []
        match = " OR ".join(f'"{term}"' for term in terms)
        return [row["chunk_id"] for row in self.db.execute(
            "SELECT chunk_id FROM review_terms WHERE review_terms MATCH ? AND shop_id = ? "
            "ORDER BY bm25(review_terms), chunk_id LIMIT ?", (match, shop_id, limit))]

    def chunks(self, ids: list[str]) -> dict[str, IndexedChunk]:
        """按片段 ID 从 SQLite 批量读出正文、评价引用和版本。"""
        if not ids:
            return {}
        placeholders = ",".join("?" for _ in ids)
        rows = self.db.execute("SELECT c.chunk_id, c.source_key, c.text, s.shop_id, s.revision "
                               "FROM review_chunk c JOIN review_source s ON s.source_key = c.source_key "
                               f"WHERE c.chunk_id IN ({placeholders})", ids)
        return {row["chunk_id"]: IndexedChunk(row["chunk_id"], ReviewRef.from_key(row["source_key"], row["shop_id"]),
                                              row["revision"], row["text"]) for row in rows}


def sync_reviews(source: ReviewApi, index: ReviewIndex, shop_id: int | None = None) -> dict[str, int]:
    """比对 Java 和本地的评价版本，更新变化的原文并删除已不可见的记录。"""
    manifest = source.manifest(shop_id)
    indexed = index.indexed_revisions(shop_id)
    changed = [ref for ref, revision in manifest.items() if indexed.get(ref) != revision]
    updates = source.verify(changed)
    # 同一原文可能更换关联店铺。先删除旧归属，再写入重新复核过的正文。
    removed = (indexed.keys() - manifest.keys()) | (indexed.keys() & (set(changed) - updates.keys()))
    for ref in removed:
        index.remove(ref)
    for evidence in updates.values():
        index.replace(evidence)
    return {"visible": len(manifest), "indexed": len(updates), "removed": len(removed),
            "unchanged": len(manifest) - len(changed)}


def main() -> None:
    """读取命令行参数，执行一次或定时执行评价同步，并打印每轮统计。"""
    parser = argparse.ArgumentParser(description="导入或增量同步黑马点评的可见评价")
    parser.add_argument("command", choices=["sync"])
    parser.add_argument("--shop-id", type=int)
    parser.add_argument("--index-dir", type=Path, default=DEFAULT_INDEX_DIR)
    parser.add_argument("--watch", type=float, metavar="SECONDS", help="按指定秒数重复同步")
    args = parser.parse_args()
    if (args.shop_id is not None and args.shop_id <= 0) or (args.watch is not None and args.watch <= 0):
        parser.error("商家 ID 和轮询间隔必须大于 0")

    try:
        with ReviewApi.from_env() as source, ReviewIndex(args.index_dir, ReviewEmbeddings()) as index:
            while True:
                try:
                    print(sync_reviews(source, index, args.shop_id), flush=True)
                except ReviewSourceError as cause:
                    if args.watch is None:
                        raise
                    print(f"本轮同步未完成：{cause}", flush=True)
                if args.watch is None:
                    return
                time.sleep(args.watch)
    except ReviewSourceError as cause:
        parser.exit(1, f"{cause}\n")
    except KeyboardInterrupt:
        return


if __name__ == "__main__":
    main()
