# 云同步设计

还没有接任何云端。这份文档说明已经留好的部分，以及以后怎么接。

## 已经在代码里的

- **文章就是文件。** 每篇是一个带 front matter 的 `.md`，和网站 `src/content/posts/*.md` 的格式一致。SQLite 只存能从文件重建的索引、阅读位置和图片队列。
- **每篇有固定的 UUID**（不用标题或文件名），改名不会变成另一篇。
- `docs` 表里有 `hash`（当前内容的 SHA-256）、`base_hash`、`base_version`（上次同步成功时的内容和远端版本）。
- `core/Sync.kt`：`RemoteStore` 是云端要实现的接口；`SyncPlanner.decide` 决定每篇文章怎么办，是没有平台依赖的纯函数，带单元测试。PC 和网页版可以直接用，或者照测试移植。
- **图片按内容寻址**（文件名是 SHA-256），同一张图不会重复上传，设备之间也不会冲突。

## 判断规则

比较三样东西：本地内容、远端内容、上次同步时的内容。

| 本地 | 远端 | 结果 |
|---|---|---|
| 没变 | 没变 | 什么都不做 |
| 改了 | 没变 | 上传 |
| 没变 | 改了 | 下载 |
| 改了 | 改了，内容相同 | 只更新记录 |
| 改了 | 改了，内容不同 | 两份都留，远端那份另存为一篇 |
| 删了 | 没变 | 删除远端 |
| 删了 | 改了 | 下载（改动优先于删除） |
| 改了 | 删了 | 上传（改动优先于删除） |

不按时间戳覆盖，因为手机和电脑的时钟不可信。上传必须带 `ifMatch`；远端已经变了就重新判断，不硬写。

## 建议的做法：Worker + R2 + D1

网站已经在 Cloudflare 上，这样最省事，也方便以后的网页版：

- R2 存正文：`docs/<id>/<hash>.md`，只增不改，天然有历史版本。
- D1 存一张表：`id, version, hash, deleted, seq`。`seq` 递增，就是 `changes(cursor)` 的游标。
- Worker 三个接口：`GET /changes?after=`、`GET /docs/:id`、`PUT /docs/:id`（`If-Match`）。用 Cloudflare Access 或一个长令牌认证。
- 客户端触发时机：打开应用、停笔几秒后、系统任务（和图片上传共用 `JobScheduler`）。

## 发布到网站

和同步是两件事：草稿同步到自己的云端，写完再发布。发布等于用 GitHub Contents API 把文件提交到 `KiriKira/Kirikira.moe` 的 `src/content/posts/<slug>.md`，推到 `main` 后网站会自动部署。

- 需要一个只对该仓库有 Contents 写权限的 fine-grained token，用 `Secrets` 保存。
- 文件名就是网址，所以发布时要让人确认 slug；已发布的文章记住 slug 和 blob sha，再次发布就是更新。
- 已有评论的文章不能改 `cid`。编辑器只改写动过的 front matter 字段，其他字段原样保留，已有测试保证。
- 还有图片没上传时不允许发布。
