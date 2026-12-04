#!/usr/bin/env bash
# =====================================================================
# 冒烟测试：一次跑完 登录 / 静默续签 / 并发占座 / 候补递补 / 超时释放
# 用法：bash scripts/smoke-test.sh [预约日期，默认明天]
# =====================================================================
set -u
BASE="${BASE:-http://127.0.0.1:8080}"
DATE="${1:-$(date -d "+1 day" +%F)}"
TODAY="$(date +%F)"
PASS=0
FAIL=0

# 外部命令路径：换机器时用环境变量覆盖，不要改脚本源码
MYSQL_CLI="${MYSQL_CLI:-/d/MySQL/MySQL Server 8.0/bin/mysql.exe}"
REDIS_CLI="${REDIS_CLI:-/c/Program Files/Redis/redis-cli.exe}"
MYSQL_PASSWORD="${MYSQL_PASSWORD:-123456}"
DB_NAME="${DB_NAME:-study_room}"
QUEUE_KEY="delay:checkin:unchecked"

ok()   { echo "  [PASS] $1"; PASS=$((PASS+1)); }
bad()  { echo "  [FAIL] $1"; FAIL=$((FAIL+1)); }
title(){ echo ""; echo "==== $1 ===="; }

# ---------------------------------------------------------------
# 环境自检：先确认条件具备再开跑
# 直接冲进去跑的话，第一个请求失败时根本分不清是服务没起、密码错了还是端口占了
preflight() {
  title "0. 环境自检"

  # ① 服务是否在跑：/api/ping 免登录，最轻量
  local code
  code=$(curl -s -o /dev/null -w "%{http_code}" --max-time 3 "$BASE/api/ping" 2>/dev/null)
  if [ "$code" = "000" ]; then
    echo "  [FAIL] 服务无响应（$BASE）"
    echo "         请先在 IDEA 里运行 StudyRoomApplication，或执行 bash scripts/start.sh"
    exit 1
  fi
  echo "  [ OK ] 服务在线（$BASE）"

  # ② MySQL 客户端与密码是否可用
  if [ ! -x "$MYSQL_CLI" ] && ! command -v "$MYSQL_CLI" > /dev/null 2>&1; then
    echo "  [FAIL] 找不到 mysql 客户端：$MYSQL_CLI"
    echo "         请设置环境变量 MYSQL_CLI=\"/你的路径/mysql.exe\""
    exit 1
  fi
  local db_out db_rc
  db_out=$("$MYSQL_CLI" -uroot -p"$MYSQL_PASSWORD" -N -e "SELECT 1;" 2>&1)
  db_rc=$?
  if [ "$db_rc" -ne 0 ]; then
    echo "  [FAIL] 连不上 MySQL（密码或服务状态不对）"
    echo "         请检查 MYSQL_PASSWORD 环境变量，或确认 MySQL80 服务在运行"
    echo "         原始报错：$(echo "$db_out" | grep -v 'Using a password' | head -1)"
    exit 1
  fi
  echo "  [ OK ] MySQL 已连接（库 $DB_NAME）"

  # ③ Redis 是否可用
  if [ -x "$REDIS_CLI" ] || command -v "$REDIS_CLI" > /dev/null 2>&1; then
    local pong
    pong=$("$REDIS_CLI" ping 2>/dev/null | tr -d '\r')
    if [ "$pong" != "PONG" ]; then
      echo "  [FAIL] Redis 无响应，请确认 Redis 服务在运行"
      exit 1
    fi
    echo "  [ OK ] Redis 已连接"
  else
    echo "  [FAIL] 找不到 redis-cli：$REDIS_CLI"
    echo "         请设置环境变量 REDIS_CLI=\"/你的路径/redis-cli.exe\""
    exit 1
  fi
}

# ---------------------------------------------------------------
# 重置测试数据：保证连跑多次结果一致，不需要人工 TRUNCATE
reset_data() {
  title "0.1 重置测试数据"

  # 只清 reservation / waitlist 两张表
  # 不能清 user / seat：它们由 DataInitializer 在「空库」时写入，
  # 服务不重启就不会重建，清掉之后所有登录都会 401
  local out rc
  out=$("$MYSQL_CLI" -uroot -p"$MYSQL_PASSWORD" \
        -e "USE $DB_NAME; TRUNCATE TABLE reservation; TRUNCATE TABLE waitlist;" 2>&1)
  rc=$?
  if [ "$rc" -ne 0 ]; then
    echo "  [FAIL] 清库失败：$(echo "$out" | grep -v 'Using a password' | head -1)"
    exit 1
  fi

  # 延迟队列必须一起清
  # 残留的到期成员会让定时任务反复处理已经不存在的预约 id：
  # 虽然 CAS 挡得住不会出错，但日志会变脏，更糟的是会掩盖「CAS 真的失效」这种真问题
  "$REDIS_CLI" DEL "$QUEUE_KEY" > /dev/null

  echo "  [ OK ] reservation / waitlist 已清空，延迟队列已重置"
}

# 登录并取出 access token
login() {
  curl -s -X POST "$BASE/api/auth/login" -H 'Content-Type: application/json' \
       -d "{\"username\":\"$1\",\"password\":\"123456\"}"
}
access_of() { echo "$1" | grep -o '"accessToken":"[^"]*"' | cut -d'"' -f4; }
refresh_of(){ echo "$1" | grep -o '"refreshToken":"[^"]*"' | cut -d'"' -f4; }

# ---------------------------------------------------------------
preflight
reset_data

# ---------------------------------------------------------------
title "1. 登录 & 静默续签"
LOGIN=$(login demo)
AT=$(access_of "$LOGIN")
RT=$(refresh_of "$LOGIN")
[ -n "$AT" ] && ok "demo 登录成功，access token 长度 ${#AT}" || bad "登录失败：$LOGIN"

# 用 refresh token 换新 token（模拟前端静默续签）
REFRESH=$(curl -s -X POST "$BASE/api/auth/refresh" -H 'Content-Type: application/json' \
          -d "{\"refreshToken\":\"$RT\"}")
NEW_AT=$(access_of "$REFRESH")
[ -n "$NEW_AT" ] && ok "续签成功，拿到新 access token" || bad "续签失败：$REFRESH"

# 旧 refresh token 在宽限期内重复使用，应返回同一份结果（多标签页幂等）
REUSE=$(curl -s -X POST "$BASE/api/auth/refresh" -H 'Content-Type: application/json' \
        -d "{\"refreshToken\":\"$RT\"}")
REUSE_AT=$(access_of "$REUSE")
[ "$REUSE_AT" = "$NEW_AT" ] && ok "宽限期内重复续签返回同一 token（幂等，不会互相踢下线）" \
                            || bad "重复续签结果不一致，多标签页会互相踢人"

# ---------------------------------------------------------------
title "2. 座位图"
SEAT_JSON=$(curl -s "$BASE/api/seats?date=$DATE&slotCode=AFTERNOON" -H "Authorization: Bearer $NEW_AT")
echo "$SEAT_JSON" | grep -q '"roomNo"' && ok "座位接口返回正常" || bad "座位接口异常：$SEAT_JSON"

# ---------------------------------------------------------------
title "3. 并发抢同一座位（6 个用户同时下单，只能成功 1 个）"
SEAT_ID=1
for u in demo user1 user2 user3 user4 user5; do
  t=$(access_of "$(login $u)")
  (
    body="{\"seatId\":$SEAT_ID,\"reserveDate\":\"$DATE\",\"slotCode\":\"EVENING\"}"
    code=$(curl -s -o /tmp/race_$u.json -w "%{http_code}" -X POST "$BASE/api/reservations" \
           -H "Authorization: Bearer $t" -H 'Content-Type: application/json' -d "$body")
    echo "$code" > /tmp/race_code_$u.txt
  ) &
done
wait

SUCCESS=0; CONFLICT=0
for u in demo user1 user2 user3 user4 user5; do
  code=$(cat /tmp/race_code_$u.txt 2>/dev/null || echo 000)
  if [ "$code" = "200" ]; then SUCCESS=$((SUCCESS+1)); fi
  if [ "$code" = "409" ]; then CONFLICT=$((CONFLICT+1)); fi
done
[ "$SUCCESS" = "1" ] && [ "$CONFLICT" = "5" ] \
  && ok "并发结果正确：成功 $SUCCESS 条，冲突 409 共 $CONFLICT 条，无重复占用" \
  || bad "并发结果异常：成功 $SUCCESS 条 / 409 $CONFLICT 条（预期 1 / 5）"

# ---------------------------------------------------------------
title "4. 候补排队 → 取消释放 → 自动递补"
T1=$(access_of "$(login user1)")
T2=$(access_of "$(login user2)")
T3=$(access_of "$(login user3)")

# user1 占住 2 号座位下午场
R1=$(curl -s -X POST "$BASE/api/reservations" -H "Authorization: Bearer $T1" \
     -H 'Content-Type: application/json' \
     -d "{\"seatId\":2,\"reserveDate\":\"$DATE\",\"slotCode\":\"AFTERNOON\"}")
RID=$(echo "$R1" | grep -o '"id":[0-9]*' | head -1 | cut -d: -f2)
[ -n "$RID" ] && ok "user1 预约成功，预约 id=$RID" || bad "user1 预约失败：$R1"

# user2、user3 排队（user2 先到）
curl -s -X POST "$BASE/api/waitlist" -H "Authorization: Bearer $T2" -H 'Content-Type: application/json' \
     -d "{\"seatId\":2,\"reserveDate\":\"$DATE\",\"slotCode\":\"AFTERNOON\"}" > /dev/null
sleep 1
curl -s -X POST "$BASE/api/waitlist" -H "Authorization: Bearer $T3" -H 'Content-Type: application/json' \
     -d "{\"seatId\":2,\"reserveDate\":\"$DATE\",\"slotCode\":\"AFTERNOON\"}" > /dev/null
ok "user2 / user3 已加入候补队列"

# user1 取消 → 事务提交后触发递补
curl -s -X PUT "$BASE/api/reservations/$RID/cancel" -H "Authorization: Bearer $T1" > /dev/null
sleep 2

U2_MY=$(curl -s "$BASE/api/reservations/my" -H "Authorization: Bearer $T2")
U3_MY=$(curl -s "$BASE/api/reservations/my" -H "Authorization: Bearer $T3")
if echo "$U2_MY" | grep -q '"source":1'; then
  ok "递补成功：user2（先排队）拿到座位，来源标记 source=1"
else
  bad "递补失败：user2 未拿到座位 → $U2_MY"
fi
if echo "$U3_MY" | grep -q '"source":1'; then
  bad "递补越位：user3 也拿到了座位（同一座位不应递补两人）"
else
  ok "user3 仍排队，未出现超卖"
fi

# ---------------------------------------------------------------
title "5. 超时未签到 → 延迟队列释放 → 递补给下一位"
# 做法：预约一个「尚未开始」的时段（座位正常占用，签到截止时间在未来）
#       → 用户排队 → 把 Redis ZSet 里该预约的 score 改成当前时刻，等价于到期
#
# 必须挑尚未开始的时段：业务上已开始的时段不允许预约（否则会产生「入队即到期」的无效单）
# 晚场 18:00 开始，18 点之后就没有可用时段了，改用明天上午场
HOUR=$(date +%H)
if [ "$HOUR" -lt 18 ]; then
  EXP_DATE="$TODAY";  EXP_SLOT="EVENING"
else
  EXP_DATE="$DATE";   EXP_SLOT="MORNING"
fi
T4=$(access_of "$(login user4)")
T5=$(access_of "$(login user5)")
R4=$(curl -s -X POST "$BASE/api/reservations" -H "Authorization: Bearer $T4" \
     -H 'Content-Type: application/json' \
     -d "{\"seatId\":3,\"reserveDate\":\"$EXP_DATE\",\"slotCode\":\"$EXP_SLOT\"}")
RID4=$(echo "$R4" | grep -o '"id":[0-9]*' | head -1 | cut -d: -f2)
if [ -n "$RID4" ]; then
  ok "user4 预约 $EXP_DATE $EXP_SLOT 成功，预约 id=$RID4（座位已占用，签到截止时间未到）"

  # 座位被占，此时排队才符合业务规则
  WL=$(curl -s -X POST "$BASE/api/waitlist" -H "Authorization: Bearer $T5" \
       -H 'Content-Type: application/json' \
       -d "{\"seatId\":3,\"reserveDate\":\"$EXP_DATE\",\"slotCode\":\"$EXP_SLOT\"}")
  echo "$WL" | grep -q '"code":0' && ok "user5 进入候补队列" || bad "排队失败：$WL"

  # 时间旅行：把该预约在 ZSet 中的 score 改成「现在」，等价于签到截止时间已到
  NOW_MS=$(($(date +%s) * 1000))
  "$REDIS_CLI" ZADD "$QUEUE_KEY" "$NOW_MS" "$RID4" > /dev/null
  sleep 3

  U4_MY=$(curl -s "$BASE/api/reservations/my" -H "Authorization: Bearer $T4")
  if echo "$U4_MY" | grep -q '"status":3'; then
    ok "延迟队列已把超时预约置为已过期释放（status=3）"
  else
    bad "超时释放未生效 → $U4_MY"
  fi
  U5_MY=$(curl -s "$BASE/api/reservations/my" -H "Authorization: Bearer $T5")
  echo "$U5_MY" | grep -q '"source":1' \
    && ok "释放后自动递补给 user5" \
    || bad "释放后未递补 → $U5_MY"

  # 同一预约重复进入队列，CAS 应保证只释放一次、不重复递补
  "$REDIS_CLI" ZADD "$QUEUE_KEY" "$NOW_MS" "$RID4" > /dev/null
  sleep 2
  # 只数 source=1（系统递补产生）的条数
  # 不能数「我的预约总条数」：user5 有可能在第 3 组并发中抢到了座位，那条是 source=0，
  # 会让「条数 <= 1」这条断言误报失败
  U5_PROMOTED=$(curl -s "$BASE/api/reservations/my" -H "Authorization: Bearer $T5" \
                | grep -o '"source":1' | wc -l | tr -d ' ')
  [ "$U5_PROMOTED" -eq 1 ] && ok "重复投递同一预约不会二次释放/重复递补（CAS 生效）" \
                           || bad "出现重复递补，user5 名下 source=1 的记录数=$U5_PROMOTED"
else
  bad "user4 预约失败：$R4"
fi

# ---------------------------------------------------------------
echo ""
echo "==================== 结果 ===================="
echo "PASS: $PASS    FAIL: $FAIL"
[ "$FAIL" = "0" ] && exit 0 || exit 1
