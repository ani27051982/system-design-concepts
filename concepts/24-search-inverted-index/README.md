# 24. Search with an Inverted Index

Scanning every document per query does not scale. A search engine instead builds an inverted index: for each term, the documents containing it and how often. Text is first analyzed (lowercased, split into tokens, stop words dropped, words reduced to a stem) and queries go through the same analysis, so `searching` finds `searched`. Matching documents are then ranked with BM25, which rewards term frequency with diminishing returns, boosts rare terms through inverse document frequency, and normalizes for document length.

```mermaid
flowchart LR
    D["Documents"] --> A["Analyzer: lowercase, stop words, stem"]
    A --> I["Inverted index: term -> doc, tf"]
    Q["Query"] --> QA["Same analyzer"]
    QA --> M["Look up postings"]
    I --> M
    M --> B["BM25 score per doc"]
    B --> R["Ranked results"]
```

## Tradeoffs

- Index time work (analysis, postings) makes queries fast but writes slower, and the index must be updated or rebuilt as documents change.
- Aggressive stemming raises recall but hurts precision, and the tiny stemmer here also misses pairs (`searches` becomes `searche`); stop-word removal saves space but breaks phrases like 'to be or not to be'.
- BM25 or TF-IDF ranks by lexical match only; semantic matches need embeddings, often combined in a hybrid search.
- Sharding spreads the index but scoring needs global statistics (document frequency), or scores differ per shard.

## Interview angle

- Why is an inverted index faster than scanning, and what does a posting list contain?
- Explain TF-IDF/BM25: why does a rare term matter more than a common one?
- How would you shard and replicate a search index, and what happens to ranking across shards?
- How do you keep search results fresh when documents update constantly?

## In the wild

Lucene, which underlies Elasticsearch, OpenSearch and Solr, is built around inverted indexes, and BM25 has been Lucene's default similarity since version 6.

## Code

- [Python implementation](../../python/search_inverted_index.py)
- [Python tests](../../python/tests/test_search_inverted_index.py)
- [Java implementation](../../java/src/main/java/SearchInvertedIndex.java)
- [Java tests](../../java/src/test/java/SearchInvertedIndexTest.java)

## Run

```bash
# Python tests (from the repo root)
cd python && python3 -m pytest -q tests/test_search_inverted_index.py && python3 search_inverted_index.py && cd ..

# Java tests (needs Java 17+ and Maven)
cd java && mvn -q test -Dtest=SearchInvertedIndexTest && cd ..

# Java demo without Maven
mkdir -p out && javac -d out java/src/main/java/SearchInvertedIndex.java && java -cp out SearchInvertedIndex
```
