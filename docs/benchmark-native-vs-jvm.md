# Benchmark: Quarkus native vs JVM

> Note (2026-12-26): a snapshot from before two fixes. Forum search now uses a full-text index (2.1),
> and the application's sessions switch `innodb_snapshot_isolation` off (2.2).

This compares the native build with the JVM build of the backend under the production constraint of
**one long-running instance with a 1 GiB memory limit**. Startup time is recorded but plays no part
in the conclusions.

- Measured: 2026-12-14, on commit `ef69922` (master).
- Interactive report: https://claude.ai/artifact/135vCk3M3pfvyvjAUEC5YT

Everything needed to repeat the run on another machine is below. All scripts appear in full.

---

## 1. Summary of results

| | Native | JVM, G1 with 60 % heap | JVM with no flags (Serial GC, 256 MiB heap) |
|---|---|---|---|
| Memory when idle | 91–107 MiB | 321–336 MiB | 255 MiB |
| Peak memory (limit 1024 MiB) | 475 MiB | **970 MiB** | 679 MiB |
| Highest rate held, realistic mix | 400 req/s (ceiling ~567) | 400 req/s (ceiling ~585) | 400 req/s (ceiling ~593) |
| Highest rate held, no search | 800 / 1000 req/s (ceiling 818–933) | 1000 / 1000 req/s (ceiling ~1130) | not run |
| App CPU per request, steady state | 2.6–3.2 ms | 2.1–2.5 ms | 2.1–2.3 ms |
| Warm-up | none | ~90 s; the first 30 s cost ~4× native's CPU | same as G1 |
| Startup | 0.09 s | 3.4 s | 3.4 s |

"Held" means the whole 60 s window ran with 0 dropped requests and less than 1 % errors. The
"ceiling" is the highest rate any window actually achieved.

**Findings**

1. **Memory is the binding constraint at 1 GiB.** Native peaks under 500 MiB. The JVM with
   `-XX:+UseG1GC -XX:MaxRAMPercentage=60` grew to 970 MiB and did not give the memory back. With
   image uploads on top, that risks an OOM kill. With no flags, the JVM chose Serial GC and a 256 MiB
   heap inside the 1 GiB container, and peaked at 680 MiB.
2. **With realistic traffic, the database limits both builds.** Search is 3 % of requests and runs
   `LOWER(col) LIKE '%term%'` over every post and answer (`ForumPostOrm.search`). That saturates the
   two DB cores at about 570–590 req/s whichever build is serving.
3. **When the app is the limit, the JVM is 20–35 % faster.** This was the mix without search, after
   warm-up. It costs roughly 30 % less CPU per request, and its p95 latency is lower and more stable.
4. **MariaDB 12.3 rejects some concurrent writes.** In every run up to 0.1 % of requests failed with
   `Record has changed since last read in table 'FORUM_POSTS'`, almost all of them on new answers
   (see 2.2).
   The cause is `innodb_snapshot_isolation=ON`, the default since MariaDB 11.6. The runtime makes no
   difference.
5. **Native run 1 of the realistic mix was an outlier.** It stalled at ~360 req/s while neither the
   app (1.6 of 4 cores) nor the DB (1.1 of 2 cores) was saturated. The repeat run reached 567 req/s.
   Treat it as host noise, which is why every comparison was run twice in ABBA order.

**Recommendation for production (8 cores, 1 GiB for the app):** stay on native. If the JVM is ever
used, set the heap explicitly, for example G1 with `-Xmx384m` (or `MaxRAMPercentage=40`), plus caps on
`MaxMetaspaceSize` and `ReservedCodeCacheSize`, then measure again.

---

## 2. Bottlenecks found

Listed in the order they hit as load rises. Numbers come from the runs in section 12.

### 2.1 Forum search saturates the database (both builds, first limit)

- **Where:** `ForumPostOrm.search` → `termsClause` builds `AND LOWER(col) LIKE '%term%' ESCAPE '!'` for
  every search term, against `FORUM_POSTS.search_text`/`title` and `FORUM_ANSWERS.search_text`. A
  leading `%` rules out any index, so every search scans all posts and all answers.
- **Evidence:**
  - Search median is 63–68 ms at 200 req/s and 95–101 ms at 400 req/s. Every other endpoint has a
    median of 3–10 ms.
  - In the saturated phases (600–1000 req/s), 117 of 131 active queries sampled from the DB process
    list were the two search queries (`select p1_0.id,fa1_0.id,… from FORUM_ANSWERS … join`, and
    `select fp1_0.id,fp1_0.creationDate from FORUM_POSTS … left join` in "Creating sort index").
  - At 3 % of the traffic, search pins the two DB cores at about 570–590 req/s, whichever build
    serves. Without search, the same DB handles over 1,100 req/s at 1.9 cores.
- **Impact:** this is the real throughput ceiling of the system. Search also gets slower as the
  forum grows, because its cost scales with the total amount of text.
- **Fix options:**
  - A `FULLTEXT` index on the search columns, queried with `MATCH … AGAINST` in boolean mode
    (`+term*`). Note that this matches whole words and prefixes, not arbitrary substrings.
  - Or cap and cache: a short TTL cache per query string, plus a minimum term length of 3.

### 2.2 New answers fail under concurrency on MariaDB ≥ 11.6 (both builds)

- **Symptom:** `java.sql.SQLException: Record has changed since last read in table 'FORUM_POSTS'`
  (also `'FORUM_TOPIC'`), error 1020 / SQLState HY000. Clients get a 500.
- **Where:** almost all of them in `ForumAnswerOrm.addAnswerTransactional`:
  - In native run 2 plus JVM G1 run 1, 163 of 175 traced failures came from this method; the rest
    came from `ForumCounters.adjust` and `ForumPostOrm.markRead`.
  - The method reads the post with a plain `em.find(ForumPost.class, postId)`, which takes no lock.
    It then runs `UPDATE`s on the same row (`ForumCounters.adjust(... "answerCount" ...)`, then
    `UPDATE ForumPost p SET p.lastActivityAt = …`).
  - If a concurrent vote, view or answer changed that post or topic row in between, MariaDB's
    `innodb_snapshot_isolation` (default `ON` since 11.6, so prod's 12.3 has it) aborts the
    statement instead of waiting.
- **Rate:** 0.01–0.09 % of all requests, but almost all of them are new answers. That is about 1 % of
  answer posts at 400 req/s and about 5 % near saturation. The test spreads writes over 5,000 posts but only 20
  topics. In a real forum the conflicts concentrate on whichever thread is active, so a busy thread is
  where users will see them.
- **Fix options, best first:**
  1. Lock the post first: `em.find(ForumPost.class, postId, LockModeType.PESSIMISTIC_WRITE)`, which
     `votePost` already does. The later updates then can't conflict.
  2. Retry the transaction on error 1020, as the Rust port does for deadlocks.
  3. Set `innodb_snapshot_isolation=OFF` on the server, which restores the pre-11.6 behaviour. This
     hides the issue rather than fixing it.

### 2.3 Native runtime: higher CPU per request (app-bound ceiling)

- Native needs 2.6–3.2 CPU-ms per request against the warm JVM's 2.1–2.5, about 30 % more: no JIT
  profile-guided optimisation, and Serial GC.
- **Effect:** with only the app as the limit (no search), native tops out at 820–930 req/s on 4
  hyper-threads against the JVM's ~1,130.
- One native window (no search, 800 req/s, run 2) had p95 825 ms with p50 8.5 ms, then 32 ms at
  1000 req/s in the same run. That pattern fits a long stop-the-world collection in the Serial GC,
  but it was not confirmed (GC logging was off).
- **Fix options:** none needed at expected load. To dig deeper, enable GC logging on the native executable
  (`-XX:+PrintGC`) and correlate the pauses with the stalls.

### 2.4 JVM runtime: memory grows to the container limit

- With `-XX:+UseG1GC -XX:MaxRAMPercentage=60` (≈614 MiB heap), the container reached 906–970 MiB of
  1024 MiB and stayed at 800–940 MiB after the load stopped. G1 rarely returns heap at this size,
  and off-heap usage (metaspace, code cache, thread stacks, Netty buffers) adds about 300–350 MiB.
- **Risk:** image uploads (`ImageIO` decoding) allocate large buffers outside the measured paths.
  At this headroom they could get the container OOM-killed.
- **Fix if the JVM is used:** `-Xmx384m` (or `MaxRAMPercentage=40`), `-XX:MaxMetaspaceSize=192m`,
  `-XX:ReservedCodeCacheSize=96m`, and optionally `-XX:+UseStringDeduplication`, then re-measure.
  The JVM with no flags (Serial GC, 256 MiB heap) peaked at 680 MiB with the same throughput,
  which shows that a small heap is enough for this app.

### 2.5 Smaller observations

- **JVM warm-up:** for the first ~90 s after start, the JVM spends up to 11 CPU-ms per request (4×
  native) and has higher p95/p99. Irrelevant for a long-running instance, but it is visible right
  after every update deploy.
- **New answers are the slowest write:** 20–27 ms median, against 7–9 ms for votes and views.
  That is the notification fan-out to thread participants (`forumNotifier.answerCreated`). Fine at
  this level, but it grows with the number of participants per thread.
- **The DB connection pool (16) was not shown to be a limit:** no acquisition timeouts in any log.

---

## 3. Test machine and topology

Original host:

| | |
|---|---|
| CPU | Intel Core i7-7700HQ, 4 cores / 8 threads, max 3.8 GHz |
| RAM | 32 GB |
| OS | Linux 6.12 (openSUSE), cgroup v2, Docker 29.7.2 with the systemd cgroup driver |
| SELinux | enforcing, so bind mounts need `:z` |

CPU pinning (`docker --cpuset-cpus`):

| Container | Logical CPUs | Memory |
|---|---|---|
| App (`wr-nvj-app`) | 0–3 | `-m 1g --memory-swap 1g` (no swap) |
| MariaDB 12.3 (`wr-nvj-db`) | 4–5 | `-m 4g`, `innodb_buffer_pool_size=1G` |
| k6 load generator | 6–7 | unlimited |

> **Caveat:** on this CPU, logical CPUs 4–7 are the hyper-thread siblings of 0–3 (`lscpu -e=CPU,CORE`).
> So the app shared physical cores with the DB and k6. That affects both builds equally, but it
> understates absolute throughput, and it is one likely source of run-to-run noise. On a machine with
> at least 8 physical cores, pin the three containers to separate physical cores. Check with
> `lscpu -e=CPU,CORE` and adjust the `--cpuset-cpus` values in the scripts.

---

## 4. Prerequisites

- Docker on cgroup v2 (`docker info --format '{{.CgroupVersion}}'` should print `2`)
- About 8 GB of free RAM for the native build
- Python 3 for the analysis
- Images:
  ```bash
  docker pull mariadb:12.3
  docker pull grafana/k6:1.3.0
  docker pull registry.access.redhat.com/ubi9/openjdk-25-runtime:latest
  docker pull quay.io/quarkus/ubi9-quarkus-mandrel-builder-image:jdk-25   # pulled by the native build anyway
  ```

All files go in one working directory, `$BENCH`:

```bash
export BENCH=$HOME/wr-bench
mkdir -p $BENCH/{k6,keys,jvmimg,results} && chmod 777 $BENCH/results   # k6 runs as uid 12345
```

---

## 5. Build both images from the same commit

Build from a separate worktree, so the repo's `target/` stays untouched.

```bash
cd /path/to/wildrovers-backend
git worktree add --detach $BENCH/src ef69922        # or the commit under test
cd $BENCH/src

# JVM (fast-jar)
./mvnw -B -q package -DskipTests
cp -r target/quarkus-app $BENCH/jvmimg/

# Native, with the same flags as CI (.github/workflows/build-native.yml); takes ~4-6 min
./mvnw -B -q package -Pnative -DskipTests \
  -Dquarkus.native.container-build=true \
  -Dquarkus.native.march=compatibility \
  -Dquarkus.native.native-image-xmx=6g
docker build -f src/main/docker/Dockerfile.native -t wr-nvj:native .
```

The native image uses the repo's `Dockerfile.native` unchanged. Its entrypoint has `-Xmx640m`, and
it uses Serial GC, the only GC Mandrel has.

`$BENCH/jvmimg/Dockerfile` (the repo has no JVM Dockerfile):

```dockerfile
FROM registry.access.redhat.com/ubi9/openjdk-25-runtime:latest
USER root
RUN mkdir -p /work/uploads && chown -R 185:0 /work && chmod -R g+rwX /work
USER 185
WORKDIR /work
COPY --chown=185:0 quarkus-app/lib/ /work/lib/
COPY --chown=185:0 quarkus-app/*.jar /work/
COPY --chown=185:0 quarkus-app/app/ /work/app/
COPY --chown=185:0 quarkus-app/quarkus/ /work/quarkus/
EXPOSE 8080
ENTRYPOINT ["sh","-c","exec java $JAVA_OPTS -Dquarkus.http.host=0.0.0.0 -Djava.util.logging.manager=org.jboss.logmanager.LogManager -jar /work/quarkus-run.jar"]
```

```bash
docker build -t wr-nvj:jvm $BENCH/jvmimg
```

To see which GC and heap the JVM picks in a 1 GiB container (it picks Serial GC, 256 MiB):

```bash
docker run --rm --cpuset-cpus 0-3 -m 1g --entrypoint java wr-nvj:jvm -XX:+PrintFlagsFinal -version \
  | grep -E ' Use(Serial|G1)GC |MaxHeapSize'
```

---

## 6. Configuration shared by both builds

JWT keys:

```bash
cd $BENCH/keys
openssl genrsa -out priv.pem 2048 && openssl rsa -in priv.pem -pubout -out pub.pem && chmod 644 *.pem
```

`$BENCH/app.env` (prod profile). The rate limiter is off, because all load comes from one IP. OTel is
off and OIDC is disabled.

```ini
SQL_URL=jdbc:mariadb://wr-nvj-db:3306/wildrovers
SQL_USER=root
SQL_PASSWORD=bench
MAILER_HOST=localhost
MAILER_PORT=25
MAILER_FROM=bench@example.invalid
MAILER_USERNAME=x
MAILER_PASSWORD=x
MAILER_AUTH_METHODS=PLAIN
MAILER_START_TLS=DISABLED
MAILER_MOCK=true
GOOGLE_CALENDAR_CREDENTIALS=test-disabled
QUARKUS_OIDC_TENANT_ENABLED=false
OTEL_DISABLED=true
RATE_LIMITER_ENABLED=false
AUTH_ACCESS_TOKEN_TTL=4h
AUTH_SESSION_ENCRYPTION_KEY=bench-session-key-0123456789abcdef
NOTIFICATION_WEBHOOK_ENCRYPTION_KEY=bench-webhook-key-0123456789abcdef
AUTHENTIK_CLIENT_SECRET=x
TRUSTED_PROXIES=127.0.0.1
JWT_PRIVATE_KEY_PATH=file:/keys/priv.pem
JWT_PUBLIC_KEY_PATH=/keys/pub.pem
FORUM_IMAGE_SIGNING_KEY=bench-image-signing-key-0123456789
CORS_ORIGINS=http://localhost:5173
```

The DB connection pool keeps its default (`DB_POOL_MAX=16`).

---

## 7. Database: schema, seed data, baseline dump

```bash
docker network create wrbench
docker run -d --name wr-nvj-db --network wrbench --cpuset-cpus 4-5 -m 4g \
  -e MARIADB_ROOT_PASSWORD=bench -e MARIADB_DATABASE=wildrovers \
  mariadb:12.3 --innodb-buffer-pool-size=1G --max-connections=300
```

Create the schema. Prod mode validates the schema, so run the JVM image once with `update` against
the empty DB, wait for `started in`, then remove it:

```bash
docker run -d --name wr-nvj-schema --network wrbench --env-file $BENCH/app.env -v $BENCH/keys:/keys:ro,z \
  -e JAVA_OPTS="-Dquarkus.hibernate-orm.schema-management.strategy=update" wr-nvj:jvm
until docker logs wr-nvj-schema 2>&1 | grep -q 'started in'; do sleep 2; done
docker rm -f wr-nvj-schema
```

`$BENCH/seed.sql` seeds 100 users (all with password `Testpass123`, bcrypt `$2a$10`), 4 categories,
20 topics, 5,000 posts, 10,000 answers, 300 events and ~5,000 post views. It uses MariaDB's `seq`
engine:

```sql
SET @now = UNIX_TIMESTAMP()*1000;
SET @pw = '$2a$10$mawR0dOlgV3KKCYgD5Ve4O3ozzy3ifB.nh4qdUKMhK3HXbTjltw2u';
INSERT INTO USER (id,email,firstName,lastName,userName,role,isActive,isBlocked,tokenVersion,regestrationDate,lastSeen,memberSince)
 SELECT seq, CONCAT('u',seq,'@example.invalid'), CONCAT('First',seq), CONCAT('Last',seq), CONCAT('user',seq),
   CASE WHEN seq<=3 THEN 'Admin' WHEN seq<=10 THEN 'Vorstand' WHEN seq<=80 THEN 'Mitglied' ELSE 'Frischling' END,
   1,0,0,@now-86400000*365,@now,'2020-01-01' FROM seq_1_to_100;
INSERT INTO SECRET (id,isVerifyed,password,user_id,pendingEmailAttempts,verificationAttempts)
 SELECT seq,1,@pw,seq,0,0 FROM seq_1_to_100;
INSERT INTO FORUM_CATEGORY (id,category,creationDate,position,post_role,topicCount,visibility,user_id)
 SELECT seq, CONCAT('Kategorie ',seq), @now-86400000*700, seq, 'Frischling', 5, IF(seq<=2,'Besucher','Mitglied'), 1 FROM seq_1_to_4;
INSERT INTO FORUM_TOPIC (id,creationDate,postCount,topic,views,category_id,user_id,content_changed_at)
 SELECT seq, @now-86400000*600, 250, CONCAT('Thema ',seq), 0, ((seq-1) DIV 5)+1, 1, @now FROM seq_1_to_20;
INSERT INTO FORUM_POSTS (id,answerCount,content,search_text,creationDate,last_activity_at,likes,dislikes,locked,pinned,title,views,user_id,topic_id,content_changed_at)
 SELECT seq, 2,
   CONCAT('<p>', REPEAT(CONCAT('Beitrag ',seq,' über Ausfahrt, Zelt und Grillabend am See. '), 1+(seq MOD 12)), '</p>'),
   CONCAT(REPEAT(CONCAT('Beitrag ',seq,' über Ausfahrt, Zelt und Grillabend am See. '), 1+(seq MOD 12))),
   @now-60000*(5000-seq)*30, @now-60000*(5000-seq)*29, seq MOD 7, 0, 0, IF(seq MOD 250=0,1,0),
   CONCAT('Post ',seq,' ', ELT(1+(seq MOD 5),'Ausfahrt','Grillen','Material','Treffen','Termine')), seq MOD 100,
   1+(seq MOD 100), 1+(seq MOD 20), @now FROM seq_1_to_5000;
INSERT INTO FORUM_ANSWERS (id,content,search_text,creationDate,likes,dislikes,user_id,post_id)
 SELECT seq, CONCAT('<p>Antwort ',seq,' – bin dabei, bringe Holz und Kohle mit. ', REPEAT('Text ', seq MOD 40),'</p>'),
   CONCAT('Antwort ',seq,' bin dabei bringe Holz und Kohle mit'),
   @now-60000*(10000-seq)*14, seq MOD 3, 0, 1+((seq*7) MOD 100), 1+((seq-1) MOD 5000) FROM seq_1_to_10000;
INSERT INTO EVENT (id,description,event_date,event_end_date,location,reuses_forum_post,title,creator_id)
 SELECT seq, CONCAT('Termin ',seq,' Beschreibung'), NOW() - INTERVAL 600 DAY + INTERVAL seq*3 DAY,
   NOW() - INTERVAL 600 DAY + INTERVAL seq*3 DAY + INTERVAL 4 HOUR, 'Vereinsheim', 0, CONCAT('Termin ',seq), 1+(seq MOD 10) FROM seq_1_to_300;
-- IGNORE: the generator produces duplicate (user, post) pairs, which UK_FORUM_POST_VIEWS_USER_POST rejects
INSERT IGNORE INTO FORUM_POST_VIEWS (id,viewed_at,post_id,user_id)
 SELECT seq, @now-3600000, 1+((seq*37) MOD 5000), 1+(seq MOD 100) FROM seq_1_to_20000;
```

Load the seed. Move every Hibernate sequence (`ZSEQ_*`, increment 1, nocache) past the seeded ids,
then dump the baseline that every run restores:

```bash
docker exec -i wr-nvj-db mariadb -uroot -pbench wildrovers < $BENCH/seed.sql
for s in $(docker exec wr-nvj-db mariadb -uroot -pbench wildrovers -N -e \
    "select table_name from information_schema.tables where table_schema='wildrovers' and table_type='SEQUENCE'"); do
  docker exec wr-nvj-db mariadb -uroot -pbench wildrovers -e "ALTER SEQUENCE $s RESTART WITH 1000000"
done
docker exec wr-nvj-db mariadb-dump -uroot -pbench wildrovers > $BENCH/seeded.sql
```

---

## 8. Load scenario (k6)

`$BENCH/k6/mixed.js`. `setup()` logs in 20 users (`user11`–`user30`) with real bcrypt logins and uses
the `wr_at` access cookie as a Bearer token, which also bypasses the CSRF filter. Each iteration is
exactly one request, so iterations per second equals requests per second. The executor is
`constant-arrival-rate`, so when the app falls behind, k6 counts the requests it couldn't start as
`dropped_iterations` instead of slowing down.

Request mix (`MIX=mixed`):

| Share | Request |
|---|---|
| 20 % | `GET /forum/topic?category=1..4` (topic list with summaries) |
| 22 % | `GET /forum/post?topic=1..20&page=0&size=20` (post list) |
| 15 % | `GET /forum/post?post=N` (single post) |
| 15 % | `GET /forum/answer?post=N&page=0&size=20` |
| 10 % | `GET /event/upcoming?summary=true` |
| 4 % | `GET /event?year=2026&summary=true` |
| 3 % | `GET /forum/search?q=Grillabend|Zelt|Kohle|Material` |
| 7 % | `POST /forum/post/view?post=N` |
| 2.5 % | `POST /forum/post/vote?post=N&type=like|dislike` |
| 1.5 % | `PUT /forum/answer?post=N` (new answer, triggers notification fan-out) |

`MIX=nosearch` redraws the search slot, so its share spreads proportionally over the others.
`MIX=version` hits only `GET /version`.

```javascript
import http from 'k6/http';
import { check } from 'k6';
import { Trend } from 'k6/metrics';

const BASE = __ENV.BASE || 'http://wr-nvj-app:8080';
const RATE = parseInt(__ENV.RATE || '100');
const DUR = __ENV.DUR || '60s';
const MIX = __ENV.MIX || 'mixed';
const H = { 'X-Requested-With': 'XMLHttpRequest', 'Origin': 'http://localhost:5173', 'Content-Type': 'application/json' };

const ops = {}; const all = new Trend('op_all', true);
for (const n of ['topics','posts','post','answers','upcoming','events','search','view','vote','answer_put','version']) ops[n] = new Trend('op_' + n, true);

export const options = {
  discardResponseBodies: true,
  scenarios: { load: { executor: 'constant-arrival-rate', rate: RATE, timeUnit: '1s', duration: DUR,
    preAllocatedVUs: Math.min(RATE * 2, 2000), maxVUs: 3000 } },
  summaryTrendStats: ['avg','med','p(90)','p(95)','p(99)','max'],
};

export function setup() {
  const tokens = [];
  for (let i = 11; i <= 30; i++) {
    const r = http.post(`${BASE}/auth/login`, JSON.stringify({ userName: `user${i}`, password: 'Testpass123' }), { headers: H, responseType: 'text' });
    const c = r.cookies;
    let tok = null;
    for (const k in c) if (k === 'wr_at') tok = c[k][0].value;
    if (!tok) throw new Error('login failed ' + r.status + ' ' + JSON.stringify(Object.keys(c)));
    tokens.push(tok);
  }
  return { tokens };
}

function rnd(n) { return 1 + Math.floor(Math.random() * n); }

export default function (data) {
  const tok = data.tokens[Math.floor(Math.random() * data.tokens.length)];
  const h = { headers: Object.assign({ Authorization: `Bearer ${tok}` }, H) };
  if (MIX === 'version') { const r = http.get(`${BASE}/version`); ops.version.add(r.timings.duration); all.add(r.timings.duration); check(r, { ok: x => x.status === 200 }); return; }
  let x = Math.random() * 100;
  if (MIX === 'nosearch') while (x >= 86 && x < 89) x = Math.random() * 100;
  let r, op;
  if (x < 20)      { op = 'topics';   r = http.get(`${BASE}/forum/topic?category=${rnd(4)}`, h); }
  else if (x < 42) { op = 'posts';    r = http.get(`${BASE}/forum/post?topic=${rnd(20)}&page=0&size=20`, h); }
  else if (x < 57) { op = 'post';     r = http.get(`${BASE}/forum/post?post=${rnd(5000)}`, h); }
  else if (x < 72) { op = 'answers';  r = http.get(`${BASE}/forum/answer?post=${rnd(5000)}&page=0&size=20`, h); }
  else if (x < 82) { op = 'upcoming'; r = http.get(`${BASE}/event/upcoming?summary=true`, h); }
  else if (x < 86) { op = 'events';   r = http.get(`${BASE}/event?year=2026&summary=true`, h); }
  else if (x < 89) { op = 'search';   r = http.get(`${BASE}/forum/search?q=${['Grillabend','Zelt','Kohle','Material'][rnd(4)-1]}`, h); }
  else if (x < 96) { op = 'view';     r = http.post(`${BASE}/forum/post/view?post=${rnd(5000)}`, null, h); }
  else if (x < 98.5) { op = 'vote';   r = http.post(`${BASE}/forum/post/vote?post=${rnd(5000)}&type=${Math.random()<0.8?'like':'dislike'}`, null, h); }
  else             { op = 'answer_put'; r = http.put(`${BASE}/forum/answer?post=${rnd(5000)}`, JSON.stringify({ content: `<p>Lasttest Antwort ${Math.random()}</p>` }), h); }
  ops[op].add(r.timings.duration); all.add(r.timings.duration);
  check(r, { ok: x => x.status >= 200 && x.status < 300 });
}
```

The events-by-year request uses `year=2026`. On a later date, change it to a year that the seeded
events cover (they span today −600 days to today +300 days).

---

## 9. Resource sampling

CPU and memory come from the container's cgroup, sampled once per second. Memory is `memory.current`,
which includes page cache; `anon` is reported next to it.

`$BENCH/sample.sh`:

```bash
#!/bin/bash
# usage: sample.sh <container> <outfile>  -- 1 Hz samples of cgroup cpu usage_usec and memory
c=$(docker inspect -f '{{.Id}}' $1)
d=/sys/fs/cgroup/system.slice/docker-$c.scope          # systemd cgroup driver
[ -d $d ] || d=/sys/fs/cgroup/docker/$c                 # cgroupfs driver
echo "ts,cpu_usec,mem_current,anon,file" > $2
while [ -d $d ]; do
  echo "$(date +%s.%N),$(awk '/usage_usec/{print $2}' $d/cpu.stat),$(cat $d/memory.current),$(awk '$1=="anon"{print $2}' $d/memory.stat),$(awk '$1=="file"{print $2}' $d/memory.stat)" >> $2
  sleep 1
done
```

---

## 10. Run drivers

Every run restores the DB from `seeded.sql`, starts the app fresh, waits for `started in`, and
records idle memory. It then steps through the load phases. Phase timestamps go to `phases.csv`, so
CPU can be computed over exactly the k6 load window (the last `DUR` seconds before each phase ends).

`$BENCH/run.sh`: realistic mix. Six 30 s windows at 100 req/s right after start (the warm-up curve),
then 60 s each at 100, 200, 300, 400, 600, 800 and 1000 req/s, then 90 s idle.

```bash
#!/bin/bash
# usage: run.sh <variant> <image> [JAVA_OPTS]
set -u
BENCH=${BENCH:?set BENCH}; V=$1; IMG=$2; JO=${3:-}
R=$BENCH/results/$V; rm -rf $R; mkdir -p $R; chmod 777 $R
ph() { echo "$1,$(date +%s.%N)" >> $R/phases.csv; }
docker rm -f wr-nvj-app >/dev/null 2>&1
docker exec wr-nvj-db mariadb -uroot -pbench -e "DROP DATABASE wildrovers; CREATE DATABASE wildrovers"
docker exec -i wr-nvj-db mariadb -uroot -pbench wildrovers < $BENCH/seeded.sql
ph start
docker run -d --name wr-nvj-app --network wrbench --cpuset-cpus 0-3 -m 1g --memory-swap 1g \
  --env-file $BENCH/app.env -e JAVA_OPTS="$JO" -v $BENCH/keys:/keys:ro,z $IMG >/dev/null
$BENCH/sample.sh wr-nvj-app $R/app.csv & S1=$!
$BENCH/sample.sh wr-nvj-db $R/db.csv & S2=$!
for i in $(seq 1 120); do docker logs wr-nvj-app 2>&1 | grep -q 'started in' && break; sleep 0.5; done
docker logs wr-nvj-app 2>&1 | grep 'started in' > $R/startup.txt
ph ready; sleep 30; ph idle_end
k6() { # name rate dur [mix]
  ph "$1_start"
  docker run --rm --network wrbench --cpuset-cpus 6-7 -v $BENCH/k6:/scripts:ro,z -v $R:/results:z \
    -e RATE=$2 -e DUR=$3 -e MIX=${4:-mixed} grafana/k6:1.3.0 run --quiet --no-color \
    --summary-export /results/$1.json /scripts/mixed.js > $R/$1.log 2>&1
  ph "$1_end"; sleep 5
}
for w in 1 2 3 4 5 6; do k6 warm$w 100 30s; done
for rate in 100 200 300 400 600 800 1000; do k6 r$rate $rate 60s; done
ph postload_start; sleep 90; ph postload_end
docker inspect -f 'oom={{.State.OOMKilled}} running={{.State.Running}} exit={{.State.ExitCode}}' wr-nvj-app > $R/state.txt
docker logs wr-nvj-app > $R/app.log 2>&1
docker rm -f wr-nvj-app >/dev/null; sleep 1; kill $S1 $S2 2>/dev/null
echo done $V
```

`$BENCH/run2.sh`: mix without search, where the app is the limit. 120 s warm-up at 200 req/s, then
60 s each at 400, 600, 800, 1000 and 1400 req/s, a 30 s `/version` burst at 6000 req/s, and 30 s idle.

```bash
#!/bin/bash
# usage: run2.sh <variant> <image> [JAVA_OPTS]   -- variant name must start with "ns-"
set -u
BENCH=${BENCH:?set BENCH}; V=$1; IMG=$2; JO=${3:-}
R=$BENCH/results/$V; rm -rf $R; mkdir -p $R; chmod 777 $R
ph() { echo "$1,$(date +%s.%N)" >> $R/phases.csv; }
docker rm -f wr-nvj-app >/dev/null 2>&1
docker exec wr-nvj-db mariadb -uroot -pbench -e "DROP DATABASE wildrovers; CREATE DATABASE wildrovers"
docker exec -i wr-nvj-db mariadb -uroot -pbench wildrovers < $BENCH/seeded.sql
ph start
docker run -d --name wr-nvj-app --network wrbench --cpuset-cpus 0-3 -m 1g --memory-swap 1g \
  --env-file $BENCH/app.env -e JAVA_OPTS="$JO" -v $BENCH/keys:/keys:ro,z $IMG >/dev/null
$BENCH/sample.sh wr-nvj-app $R/app.csv & S1=$!
$BENCH/sample.sh wr-nvj-db $R/db.csv & S2=$!
for i in $(seq 1 120); do docker logs wr-nvj-app 2>&1 | grep -q 'started in' && break; sleep 0.5; done
docker logs wr-nvj-app 2>&1 | grep 'started in' > $R/startup.txt
ph ready; sleep 10; ph idle_end
k6() {
  ph "$1_start"
  docker run --rm --network wrbench --cpuset-cpus 6-7 -v $BENCH/k6:/scripts:ro,z -v $R:/results:z \
    -e RATE=$2 -e DUR=$3 -e MIX=$4 grafana/k6:1.3.0 run --quiet --no-color \
    --summary-export /results/$1.json /scripts/mixed.js > $R/$1.log 2>&1
  ph "$1_end"; sleep 5
}
k6 warm1 200 120s nosearch
for rate in 400 600 800 1000 1400; do k6 r$rate $rate 60s nosearch; done
k6 vmax 6000 30s version
ph postload_start; sleep 30; ph postload_end
docker inspect -f 'oom={{.State.OOMKilled}} running={{.State.Running}} exit={{.State.ExitCode}}' wr-nvj-app > $R/state.txt
docker logs wr-nvj-app > $R/app.log 2>&1
docker rm -f wr-nvj-app >/dev/null; sleep 1; kill $S1 $S2 2>/dev/null
echo done $V
```

The full sequence takes about 1 h 45 min. Keep the host otherwise idle while it runs.

```bash
chmod +x $BENCH/*.sh
cd $BENCH
# Round 1, realistic mix: native, JVM G1, JVM no flags, native again as control
./run.sh native      wr-nvj:native
./run.sh jvm-g1      wr-nvj:jvm "-XX:+UseG1GC -XX:MaxRAMPercentage=60"
./run.sh jvm-default wr-nvj:jvm ""
./run.sh native-2    wr-nvj:native
# Round 2, no search, ABBA order
./run2.sh ns-native   wr-nvj:native
./run2.sh ns-jvm-g1   wr-nvj:jvm "-XX:+UseG1GC -XX:MaxRAMPercentage=60"
./run2.sh ns-jvm-g1-b wr-nvj:jvm "-XX:+UseG1GC -XX:MaxRAMPercentage=60"
./run2.sh ns-native-b wr-nvj:native
```

---

## 11. Analysis

`$BENCH/analyze.py` turns the k6 summaries and cgroup samples into one row per phase. It writes
`results/summary.json` and prints a table.

- `rps` is iterations divided by the phase duration.
- `app_cpu` and `db_cpu` are cores used, as Δ`usage_usec` divided by Δtime over the load window.
- `cpu_ms_per_req` is app CPU-seconds × 1000 divided by the number of requests.
- `mem` is the maximum of `memory.current` during the window.

```python
import csv, json, sys, os
SP = os.path.join(os.environ['BENCH'], 'results')
def load(p): return [ {k: float(v) for k, v in r.items()} for r in csv.DictReader(open(p)) if r.get('anon') ]
def window(rows, a, b): return [r for r in rows if a <= r['ts'] <= b]
def cpu(rows, a, b):
    w = window(rows, a, b)
    return (w[-1]['cpu_usec'] - w[0]['cpu_usec']) / 1e6 / (w[-1]['ts'] - w[0]['ts']) if len(w) > 1 else float('nan')
out = {}
for v in sys.argv[1:]:
    d = os.path.join(SP, v); ph = {r[0]: float(r[1]) for r in csv.reader(open(f'{d}/phases.csv'))}
    app, db = load(f'{d}/app.csv'), load(f'{d}/db.csv')
    res = {'startup': open(f'{d}/startup.txt').read().strip()[-80:], 'state': open(f'{d}/state.txt').read().strip()}
    w = window(app, ph['ready'] + 5, ph['idle_end'])
    res['idle_mem_mib'] = w[-1]['mem_current'] / 2**20; res['idle_anon_mib'] = w[-1]['anon'] / 2**20
    res['idle_cpu'] = cpu(app, ph['ready'] + 5, ph['idle_end'])
    w = window(app, ph['postload_end'] - 30, ph['postload_end'])
    res['post_mem_mib'] = w[-1]['mem_current'] / 2**20; res['post_anon_mib'] = w[-1]['anon'] / 2**20
    res['post_idle_cpu'] = cpu(app, ph['postload_start'] + 30, ph['postload_end'])
    res['peak_mem_mib'] = max(r['mem_current'] for r in app) / 2**20
    phases = []
    ns = v.startswith('ns-')
    for name in [f'warm{i}' for i in range(1, 7)] + [f'r{x}' for x in (100, 200, 300, 400, 600, 800, 1000, 1400)] + ['vmax']:
        if f'{name}_end' not in ph or not os.path.exists(f'{d}/{name}.json'): continue
        j = json.load(open(f'{d}/{name}.json'))['metrics']
        if name == 'vmax': dur, rate = 30, 6000
        elif name.startswith('warm'): dur, rate = (120, 200) if ns else (30, 100)
        else: dur, rate = 60, int(name[1:])
        b = ph[f'{name}_end']; a = b - dur
        it = j.get('iterations', {}).get('count', 0); dropped = j.get('dropped_iterations', {}).get('count', 0)
        chk = j.get('checks', {}); fails = chk.get('fails', 0)
        o = j.get('op_all', {})
        c = cpu(app, a, b)
        phases.append(dict(name=name, target=rate, rps=it / dur, dropped=dropped, err_pct=100 * fails / max(it, 1),
            p50=o.get('med'), p95=o.get('p(95)'), p99=o.get('p(99)'), max=o.get('max'),
            app_cpu=c, cpu_ms_per_req=1000 * c * dur / max(it, 1), db_cpu=cpu(db, a, b),
            mem_max_mib=max(r['mem_current'] for r in window(app, a, b)) / 2**20,
            anon_max_mib=max(r['anon'] for r in window(app, a, b)) / 2**20,
            ops={k[3:]: (round(m['med'], 1), round(m['p(95)'], 1)) for k, m in j.items() if k.startswith('op_') and k != 'op_all' and 'med' in m}))
    res['phases'] = phases; out[v] = res
json.dump(out, open(os.path.join(SP, 'summary.json'), 'w'), indent=1)
for v, res in out.items():
    print(f"== {v}: {res['state']} | {res['startup']}")
    print(f"   idle mem {res['idle_mem_mib']:.0f} MiB (anon {res['idle_anon_mib']:.0f}), idle cpu {res['idle_cpu']:.3f} | after load {res['post_mem_mib']:.0f} MiB (anon {res['post_anon_mib']:.0f}), cpu {res['post_idle_cpu']:.3f} | peak {res['peak_mem_mib']:.0f} MiB")
    print(f"   {'phase':7} {'rps':>6} {'drop':>6} {'err%':>5} {'p50':>7} {'p95':>7} {'p99':>8} {'appCPU':>6} {'ms/req':>6} {'dbCPU':>5} {'mem':>5} {'anon':>5}")
    for p in res['phases']:
        print(f"   {p['name']:7} {p['rps']:6.0f} {p['dropped']:6.0f} {p['err_pct']:5.1f} {p['p50'] or 0:7.1f} {p['p95'] or 0:7.1f} {p['p99'] or 0:8.1f} {p['app_cpu']:6.2f} {p['cpu_ms_per_req']:6.2f} {p['db_cpu']:5.2f} {p['mem_max_mib']:5.0f} {p['anon_max_mib']:5.0f}")
```

```bash
BENCH=$BENCH python3 $BENCH/analyze.py native jvm-g1 jvm-default native-2 ns-native ns-jvm-g1 ns-jvm-g1-b ns-native-b
```

Useful extra checks:

```bash
# Error classes in the app log (the 0.1 % write failures)
grep -h 'Record has changed' $BENCH/results/*/app.log | wc -l
# What the DB is busy with while saturated (sample this during a high-rate phase)
docker exec wr-nvj-db mariadb -uroot -pbench -N -e \
  "select state, left(info,90) from information_schema.processlist where command<>'Sleep' and info not like '%processlist%'"
```

Clean up:

```bash
docker rm -f wr-nvj-app wr-nvj-db; docker network rm wrbench
git -C /path/to/wildrovers-backend worktree remove --force $BENCH/src
```

---

## 12. Full results (2026-12-14)

The p50, p95 and p99 columns are latency over all requests in the window. A phase with `Dropped > 0`
was over capacity: k6 could not start everything that was requested, and the latency it shows is
mostly queueing time. Warm-up phases (`warmN`) are 30 s windows in round 1 and one 120 s window in
round 2.

### Memory and startup

"After load" is memory 90 s (round 1) or 30 s (round 2) after the last load phase ended.

| Run | Workload | Startup s | Idle MiB | After load MiB | Peak MiB | OOM-killed |
|---|---|---|---|---|---|---|
| Native run 1 | mixed | 0.092 | 91 | 135 | 304 | no |
| JVM G1 run 1 | mixed | 3.468 | 322 | 804 | 838 | no |
| JVM default run 1 | mixed | 3.440 | 255 | 637 | 679 | no |
| Native run 2 | mixed | 0.095 | 91 | 415 | 475 | no |
| Native run 1 | no search | 0.094 | 107 | 304 | 453 | no |
| JVM G1 run 1 | no search | 3.432 | 321 | 936 | 970 | no |
| JVM G1 run 2 | no search | 3.423 | 336 | 827 | 906 | no |
| Native run 2 | no search | 0.095 | 93 | 271 | 470 | no |

Idle CPU was below 0.01 cores for every run.

### Round 1: realistic mix

#### Native run 1 (outlier: stalled at ~360 req/s without saturating app or DB)

| Phase | Target/s | Achieved/s | Dropped | Err % | p50 ms | p95 ms | p99 ms | App cores | CPU-ms/req | DB cores | Max MiB |
|---|---|---|---|---|---|---|---|---|---|---|---|
| warm1 | 100 | 100.0 | 0 | 0.0 | 4.0 | 16.8 | 63.4 | 0.27 | 2.66 | 0.29 | 109 |
| warm2 | 100 | 100.0 | 0 | 0.0 | 4.1 | 13.6 | 59.4 | 0.27 | 2.7 | 0.28 | 71 |
| warm3 | 100 | 100.0 | 0 | 0.0 | 4.1 | 19.0 | 59.5 | 0.3 | 2.97 | 0.3 | 47 |
| warm4 | 100 | 100.0 | 0 | 0.0 | 4.1 | 18.4 | 64.2 | 0.29 | 2.93 | 0.29 | 40 |
| warm5 | 100 | 100.0 | 0 | 0.0 | 4.1 | 18.3 | 62.4 | 0.29 | 2.91 | 0.29 | 52 |
| warm6 | 100 | 100.0 | 0 | 0.0 | 4.2 | 17.2 | 63.0 | 0.3 | 2.97 | 0.28 | 52 |
| r100 | 100 | 100.0 | 0 | 0.0 | 4.1 | 18.7 | 61.8 | 0.3 | 2.95 | 0.29 | 42 |
| r200 | 200 | 200.0 | 0 | 0.01 | 4.2 | 30.3 | 73.2 | 0.61 | 3.06 | 0.64 | 65 |
| r300 | 300 | 300.0 | 0 | 0.02 | 5.5 | 53.0 | 100.6 | 1.03 | 3.42 | 1.04 | 76 |
| r400 | 400 | 366.6 | 2001 | 0.06 | 4690.4 | 7929.9 | 8240.0 | 1.62 | 4.42 | 1.11 | 267 |
| r600 | 600 | 358.4 | 14500 | 0.09 | 9324.3 | 10369.6 | 10705.6 | 1.6 | 4.47 | 1.06 | 304 |
| r800 | 800 | 346.4 | 27218 | 0.05 | 9667.6 | 10497.0 | 10797.4 | 1.59 | 4.6 | 1.09 | 304 |
| r1000 | 1000 | 355.6 | 38662 | 0.07 | 9488.2 | 10593.2 | 10933.4 | 1.61 | 4.52 | 1.14 | 302 |

#### JVM G1 run 1 (`-XX:+UseG1GC -XX:MaxRAMPercentage=60`)

| Phase | Target/s | Achieved/s | Dropped | Err % | p50 ms | p95 ms | p99 ms | App cores | CPU-ms/req | DB cores | Max MiB |
|---|---|---|---|---|---|---|---|---|---|---|---|
| warm1 | 100 | 100.0 | 0 | 0.0 | 5.1 | 33.2 | 83.3 | 1.1 | 10.99 | 0.36 | 507 |
| warm2 | 100 | 100.0 | 0 | 0.0 | 3.9 | 14.4 | 62.8 | 0.54 | 5.4 | 0.34 | 489 |
| warm3 | 100 | 100.0 | 0 | 0.0 | 3.6 | 19.7 | 59.8 | 0.39 | 3.86 | 0.35 | 499 |
| warm4 | 100 | 100.0 | 0 | 0.0 | 3.5 | 14.1 | 60.3 | 0.29 | 2.94 | 0.33 | 500 |
| warm5 | 100 | 100.0 | 0 | 0.0 | 3.5 | 14.7 | 63.1 | 0.27 | 2.69 | 0.33 | 499 |
| warm6 | 100 | 100.0 | 0 | 0.0 | 3.5 | 8.9 | 58.8 | 0.27 | 2.68 | 0.3 | 494 |
| r100 | 100 | 100.0 | 0 | 0.0 | 3.4 | 9.9 | 58.3 | 0.25 | 2.48 | 0.3 | 495 |
| r200 | 200 | 200.0 | 0 | 0.0 | 3.4 | 11.8 | 67.6 | 0.5 | 2.51 | 0.6 | 498 |
| r300 | 300 | 300.0 | 0 | 0.0 | 3.4 | 14.8 | 80.8 | 0.67 | 2.25 | 0.98 | 511 |
| r400 | 400 | 400.0 | 0 | 0.01 | 3.9 | 18.7 | 120.4 | 0.89 | 2.22 | 1.35 | 518 |
| r600 | 600 | 581.8 | 1093 | 0.02 | 2781.7 | 4074.1 | 4247.4 | 1.47 | 2.52 | 2.0 | 728 |
| r800 | 800 | 585.4 | 12880 | 0.05 | 5385.1 | 6135.5 | 6349.3 | 1.39 | 2.37 | 1.99 | 812 |
| r1000 | 1000 | 584.0 | 24962 | 0.04 | 5480.4 | 6069.9 | 6261.4 | 1.36 | 2.34 | 2.0 | 838 |

#### JVM default run 1 (no flags: Serial GC, 256 MiB heap)

| Phase | Target/s | Achieved/s | Dropped | Err % | p50 ms | p95 ms | p99 ms | App cores | CPU-ms/req | DB cores | Max MiB |
|---|---|---|---|---|---|---|---|---|---|---|---|
| warm1 | 100 | 100.0 | 0 | 0.0 | 5.1 | 36.4 | 142.3 | 1.14 | 11.37 | 0.33 | 451 |
| warm2 | 100 | 100.0 | 0 | 0.0 | 3.8 | 13.5 | 63.3 | 0.51 | 5.05 | 0.31 | 480 |
| warm3 | 100 | 100.0 | 0 | 0.0 | 3.5 | 11.1 | 61.0 | 0.34 | 3.36 | 0.29 | 486 |
| warm4 | 100 | 100.0 | 0 | 0.0 | 3.5 | 10.1 | 62.4 | 0.28 | 2.77 | 0.3 | 496 |
| warm5 | 100 | 100.0 | 0 | 0.0 | 3.5 | 13.9 | 60.5 | 0.25 | 2.52 | 0.3 | 506 |
| warm6 | 100 | 100.0 | 0 | 0.0 | 3.4 | 8.0 | 56.1 | 0.24 | 2.37 | 0.26 | 508 |
| r100 | 100 | 100.0 | 0 | 0.0 | 3.4 | 8.6 | 58.7 | 0.22 | 2.2 | 0.29 | 509 |
| r200 | 200 | 200.0 | 0 | 0.0 | 3.3 | 10.8 | 67.9 | 0.45 | 2.23 | 0.6 | 511 |
| r300 | 300 | 300.0 | 0 | 0.01 | 3.3 | 13.6 | 77.7 | 0.63 | 2.09 | 0.93 | 514 |
| r400 | 400 | 400.0 | 0 | 0.01 | 3.8 | 18.0 | 123.0 | 0.83 | 2.09 | 1.33 | 518 |
| r600 | 600 | 582.5 | 1050 | 0.04 | 2330.8 | 3871.9 | 4046.7 | 1.31 | 2.25 | 1.95 | 667 |
| r800 | 800 | 592.7 | 12441 | 0.05 | 5308.3 | 5877.8 | 6087.6 | 1.31 | 2.21 | 1.92 | 679 |
| r1000 | 1000 | 582.4 | 25056 | 0.05 | 5509.7 | 6042.3 | 6217.6 | 1.24 | 2.13 | 1.94 | 673 |

#### Native run 2 (control)

| Phase | Target/s | Achieved/s | Dropped | Err % | p50 ms | p95 ms | p99 ms | App cores | CPU-ms/req | DB cores | Max MiB |
|---|---|---|---|---|---|---|---|---|---|---|---|
| warm1 | 100 | 100.0 | 0 | 0.0 | 4.0 | 17.8 | 61.0 | 0.26 | 2.63 | 0.28 | 168 |
| warm2 | 100 | 100.0 | 0 | 0.0 | 4.0 | 10.3 | 62.3 | 0.26 | 2.64 | 0.29 | 180 |
| warm3 | 100 | 100.0 | 0 | 0.0 | 4.1 | 10.6 | 48.4 | 0.27 | 2.66 | 0.27 | 182 |
| warm4 | 100 | 100.0 | 0 | 0.0 | 4.1 | 12.5 | 62.0 | 0.26 | 2.64 | 0.3 | 190 |
| warm5 | 100 | 100.0 | 0 | 0.0 | 4.0 | 11.4 | 61.3 | 0.26 | 2.61 | 0.3 | 165 |
| warm6 | 100 | 100.0 | 0 | 0.0 | 4.1 | 13.4 | 62.4 | 0.27 | 2.65 | 0.3 | 133 |
| r100 | 100 | 100.0 | 0 | 0.0 | 4.1 | 17.7 | 62.9 | 0.27 | 2.74 | 0.33 | 91 |
| r200 | 200 | 200.0 | 0 | 0.0 | 4.2 | 21.3 | 74.2 | 0.59 | 2.96 | 0.66 | 57 |
| r300 | 300 | 300.0 | 0 | 0.01 | 4.6 | 25.6 | 87.0 | 0.91 | 3.02 | 1.02 | 66 |
| r400 | 400 | 400.0 | 0 | 0.02 | 5.7 | 33.4 | 126.1 | 1.25 | 3.11 | 1.42 | 80 |
| r600 | 600 | 560.7 | 2359 | 0.07 | 3852.8 | 5686.9 | 5889.9 | 1.81 | 3.23 | 1.87 | 419 |
| r800 | 800 | 566.9 | 13987 | 0.06 | 5582.0 | 6129.7 | 6351.4 | 1.7 | 2.99 | 1.89 | 472 |
| r1000 | 1000 | 566.8 | 25993 | 0.04 | 5664.8 | 6166.4 | 6390.3 | 1.7 | 3.0 | 1.91 | 475 |

### Round 2: mix without search (ABBA order)

#### Native run 1

| Phase | Target/s | Achieved/s | Dropped | Err % | p50 ms | p95 ms | p99 ms | App cores | CPU-ms/req | DB cores | Max MiB |
|---|---|---|---|---|---|---|---|---|---|---|---|
| warm1 | 200 | 200.0 | 0 | 0.0 | 3.9 | 8.1 | 19.2 | 0.52 | 2.59 | 0.28 | 233 |
| r400 | 400 | 400.0 | 0 | 0.01 | 4.4 | 12.7 | 43.0 | 1.19 | 2.98 | 0.63 | 92 |
| r600 | 600 | 600.0 | 0 | 0.02 | 4.9 | 50.0 | 329.2 | 1.87 | 3.11 | 1.01 | 218 |
| r800 | 800 | 800.0 | 0 | 0.04 | 5.8 | 49.7 | 130.8 | 2.51 | 3.13 | 1.37 | 171 |
| r1000 | 1000 | 817.9 | 10925 | 0.08 | 3762.3 | 4137.1 | 4263.3 | 2.61 | 3.19 | 1.33 | 335 |
| r1400 | 1400 | 905.2 | 29685 | 0.08 | 3419.3 | 3680.1 | 3802.5 | 2.78 | 3.07 | 1.49 | 453 |

#### JVM G1 run 1

| Phase | Target/s | Achieved/s | Dropped | Err % | p50 ms | p95 ms | p99 ms | App cores | CPU-ms/req | DB cores | Max MiB |
|---|---|---|---|---|---|---|---|---|---|---|---|
| warm1 | 200 | 200.0 | 0 | 0.01 | 3.6 | 15.8 | 379.9 | 0.95 | 4.76 | 0.31 | 633 |
| r400 | 400 | 400.0 | 0 | 0.0 | 3.5 | 7.5 | 19.3 | 1.08 | 2.7 | 0.62 | 612 |
| r600 | 600 | 600.0 | 0 | 0.01 | 3.5 | 7.7 | 20.9 | 1.28 | 2.14 | 0.94 | 616 |
| r800 | 800 | 800.0 | 0 | 0.02 | 4.0 | 12.8 | 27.5 | 1.91 | 2.39 | 1.32 | 628 |
| r1000 | 1000 | 1000.0 | 0 | 0.03 | 4.8 | 17.8 | 40.5 | 2.19 | 2.19 | 1.68 | 657 |
| r1400 | 1400 | 1134.3 | 15943 | 0.09 | 2703.7 | 2854.8 | 2930.5 | 2.63 | 2.32 | 1.88 | 970 |

#### JVM G1 run 2

| Phase | Target/s | Achieved/s | Dropped | Err % | p50 ms | p95 ms | p99 ms | App cores | CPU-ms/req | DB cores | Max MiB |
|---|---|---|---|---|---|---|---|---|---|---|---|
| warm1 | 200 | 200.0 | 0 | 0.0 | 3.5 | 12.7 | 85.0 | 0.92 | 4.61 | 0.31 | 613 |
| r400 | 400 | 400.0 | 0 | 0.0 | 3.4 | 7.3 | 19.3 | 1.01 | 2.54 | 0.61 | 596 |
| r600 | 600 | 600.0 | 0 | 0.02 | 3.5 | 7.7 | 21.0 | 1.31 | 2.18 | 0.95 | 612 |
| r800 | 800 | 800.0 | 0 | 0.01 | 4.0 | 12.2 | 25.6 | 1.97 | 2.47 | 1.32 | 616 |
| r1000 | 1000 | 1000.0 | 0 | 0.02 | 5.2 | 21.9 | 44.9 | 2.37 | 2.37 | 1.69 | 665 |
| r1400 | 1400 | 1128.7 | 16277 | 0.07 | 2722.2 | 2864.8 | 2938.2 | 2.66 | 2.36 | 1.87 | 906 |

#### Native run 2

| Phase | Target/s | Achieved/s | Dropped | Err % | p50 ms | p95 ms | p99 ms | App cores | CPU-ms/req | DB cores | Max MiB |
|---|---|---|---|---|---|---|---|---|---|---|---|
| warm1 | 200 | 200.0 | 0 | 0.01 | 4.2 | 9.8 | 28.3 | 0.57 | 2.84 | 0.3 | 119 |
| r400 | 400 | 400.0 | 0 | 0.0 | 4.4 | 11.8 | 37.5 | 1.2 | 2.99 | 0.63 | 70 |
| r600 | 600 | 600.0 | 0 | 0.01 | 4.8 | 16.2 | 47.7 | 1.84 | 3.07 | 1.0 | 93 |
| r800 | 800 | 800.0 | 0 | 0.05 | 8.5 | 824.6 | 955.2 | 2.55 | 3.19 | 1.37 | 346 |
| r1000 | 1000 | 1000.0 | 0 | 0.04 | 7.5 | 31.9 | 61.9 | 3.05 | 3.05 | 1.72 | 334 |
| r1400 | 1400 | 933.2 | 28009 | 0.06 | 3314.7 | 3533.7 | 3643.4 | 2.85 | 3.05 | 1.55 | 470 |

`GET /version` at 6,000 req/s for 30 s: both builds kept up, with p50 0.2–0.4 ms. k6 on two
hyper-threads was the limit, not the app.

---

## 13. Known pitfalls when reproducing

- **Compare only within one session.** The original host's speed varied a lot between runs and days.
  Always include a same-session control run, and alternate the order (ABBA).
- **Login is part of every k6 run's `setup()`.** 20 bcrypt logins take a few seconds and land outside
  the measured window. The CPU window is the last `DUR` seconds before each phase ends.
- **Dates in the seed are relative to the seeding time.** Re-seed rather than reuse an old
  `seeded.sql` if the events-by-year query should return data.
- **Changes to the scenario must also go into the analysis.** If you change phase names or durations
  in the run scripts, update the `dur`/`rate` mapping in `analyze.py`.
- **Without SELinux**, the `:z` on the bind mounts is harmless and can stay.
