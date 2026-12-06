#!/usr/bin/env bash
# =====================================================================
# 冒烟测试：登录 / 续签 / 并发占座 / 候补递补 / 超时释放 / 取消新规 / 候补唯一键 / 登录防爆破
# 用法：bash scripts/smoke-test.sh [预约日期，默认明天]
# =====================================================================
set -u
BASE="${BASE:-http://127.0.0.1:8080}"
DATE="${1:-$(date -d "+1 day" +%F)}"
DATE2="$(date -d "+2 day" +%F)"
DATE3="$(date -d "+3 day" +%F)"
TODAY="$(date +%F)"
PASS=0
FAIL=0

# 外部命令路径：换机器时用环境变量覆盖，不要改脚本源码
MYSQL_CLI="${MYSQL_CLI:-/d/MySQL/MySQL Server 8.0/bin/mysql.exe}"
REDIS_CLI="${REDIS_CLI:-/c/Program Files/Redis/redis-cli.exe}"
MYSQL_PASSWORD="${MYSQL_PASSWORD:-123456}"
DB_NAME="${DB_NAME:-study_room}"
QUEUE_KEY="delay:checkin:unchecked"
WAITLIST_QUEUE_KEY="delay:waitlist:expire"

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
  # 候补超时队列同理：残留成员会让任务反复处理已经不存在的候补 id
  "$REDIS_CLI" DEL "delay:waitlist:expire" > /dev/null

  # 登录防爆破的计数与锁也必须清：上一轮跑完 user1 是被锁住的，
  # 不清的话本轮第 4 组刚登录就 40104，后面全线崩
  local login_keys
  login_keys=$("$REDIS_CLI" --scan --pattern "auth:login:*" 2>/dev/null | tr -d '\r')
  for k in $login_keys; do
    "$REDIS_CLI" DEL "$k" > /dev/null
  done

  echo "  [ OK ] reservation / waitlist 已清空，延迟队列已重置"
}

# 登录并取出 access token
login() {
  curl -s -X POST "$BASE/api/auth/login" -H 'Content-Type: application/json' \
       -d "{\"username\":\"$1\",\"password\":\"123456\"}"
}
access_of() { echo "$1" | grep -o '"accessToken":"[^"]*"' | cut -d'"' -f4; }
refresh_of(){ echo "$1" | grep -o '"refreshToken":"[^"]*"' | cut -d'"' -f4; }

# 直接执行 SQL，用于造测试夹具（时间旅行、伪造历史记录）
sql() {
  "$MYSQL_CLI" -uroot -p"$MYSQL_PASSWORD" -N -B -e "USE $DB_NAME; $1" 2>&1 \
    | grep -v 'Using a password' | tr -d '\r'
}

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
# 注意这里是 17 不是 18：排队要求「距开课 ≥30 分钟」，17:00 之后到晚场只剩不到 1 小时，
# 17:30 起就会被候补有效期挡住
HOUR=$(date +%H)
if [ "$HOUR" -lt 17 ]; then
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
title "6. 取消新规：开课前 15 分钟时间窗 + 每月 3 次配额"
# 时间窗无法靠真实时间构造，直接改库里的 slot_start 做时间旅行
T2=$(access_of "$(login user2)")

# 6.1 距开课 16 分钟（>15），应当允许取消
R61=$(curl -s -X POST "$BASE/api/reservations" -H "Authorization: Bearer $T2" \
      -H 'Content-Type: application/json' \
      -d "{\"seatId\":4,\"reserveDate\":\"$DATE\",\"slotCode\":\"MORNING\"}")
RID61=$(echo "$R61" | grep -o '"id":[0-9]*' | head -1 | cut -d: -f2)
if [ -n "$RID61" ]; then
  sql "UPDATE reservation SET slot_start = DATE_ADD(NOW(), INTERVAL 16 MINUTE) WHERE id = $RID61;" > /dev/null
  C61=$(curl -s -X PUT "$BASE/api/reservations/$RID61/cancel" -H "Authorization: Bearer $T2")
  echo "$C61" | grep -q '"code":0' \
    && ok "距开课 16 分钟：取消成功" \
    || bad "距开课 16 分钟却取消失败 → $C61"
else
  bad "user2 预约失败：$R61"
fi

# 6.2 距开课 14 分钟（<15），必须拒绝，且预约状态不能变
R62=$(curl -s -X POST "$BASE/api/reservations" -H "Authorization: Bearer $T2" \
      -H 'Content-Type: application/json' \
      -d "{\"seatId\":5,\"reserveDate\":\"$DATE\",\"slotCode\":\"MORNING\"}")
RID62=$(echo "$R62" | grep -o '"id":[0-9]*' | head -1 | cut -d: -f2)
if [ -n "$RID62" ]; then
  sql "UPDATE reservation SET slot_start = DATE_ADD(NOW(), INTERVAL 14 MINUTE) WHERE id = $RID62;" > /dev/null
  C62=$(curl -s -X PUT "$BASE/api/reservations/$RID62/cancel" -H "Authorization: Bearer $T2")
  CODE62=$(echo "$C62" | grep -o '"code":[0-9]*' | head -1 | cut -d: -f2)
  ST62=$(sql "SELECT status FROM reservation WHERE id = $RID62;")
  if [ "$CODE62" = "40907" ] && [ "$ST62" = "0" ]; then
    ok "距开课 14 分钟：拒绝（40907）且预约状态仍为 0，未被误改"
  else
    bad "时间窗未生效：code=$CODE62 status=$ST62（期望 40907 / 0）"
  fi
else
  bad "user2 预约失败：$R62"
fi

# 6.3 配额：6.1 已用 1 次，再成功取消 2 次后，第 4 次必须被拒
cancel_once() {   # 参数：座位 日期 时段 token；输出业务码
  local r id
  r=$(curl -s -X POST "$BASE/api/reservations" -H "Authorization: Bearer $4" \
      -H 'Content-Type: application/json' \
      -d "{\"seatId\":$1,\"reserveDate\":\"$2\",\"slotCode\":\"$3\"}")
  id=$(echo "$r" | grep -o '"id":[0-9]*' | head -1 | cut -d: -f2)
  [ -z "$id" ] && { echo "RESERVE_FAIL"; return; }
  curl -s -X PUT "$BASE/api/reservations/$id/cancel" -H "Authorization: Bearer $4" \
    | grep -o '"code":[0-9]*' | head -1 | cut -d: -f2
}
# 用后天的时段：user2 在「明天下午」已有一条第 4 组递补来的预约，
# 「同一用户同一时段只能占一条」会挡住预约，导致后续断言全部失真
C63A=$(cancel_once 6 "$DATE2" MORNING "$T2")
C63B=$(cancel_once 7 "$DATE2" AFTERNOON "$T2")
if [ "$C63A" = "0" ] && [ "$C63B" = "0" ]; then
  ok "第 2、3 次取消均成功，本月已用满 3 次"
else
  bad "第 2/3 次取消异常：$C63A / $C63B"
fi
C63C=$(cancel_once 8 "$DATE3" MORNING "$T2")
[ "$C63C" = "40906" ] && ok "第 4 次取消被配额拦下（40906）" \
                      || bad "配额未生效：第 4 次返回 code=$C63C（期望 40906）"

# 6.4 已签到的预约不受时间窗限制：签到意味着时段已开始，若一并拦截等于隐性删功能
TDEMO=$(access_of "$(login demo)")
R64=$(curl -s -X POST "$BASE/api/reservations" -H "Authorization: Bearer $TDEMO" \
      -H 'Content-Type: application/json' \
      -d "{\"seatId\":9,\"reserveDate\":\"$DATE\",\"slotCode\":\"MORNING\"}")
RID64=$(echo "$R64" | grep -o '"id":[0-9]*' | head -1 | cut -d: -f2)
if [ -n "$RID64" ]; then
  curl -s -X PUT "$BASE/api/reservations/$RID64/checkin" -H "Authorization: Bearer $TDEMO" > /dev/null
  # 把开课时间推到 1 分钟前：若时间窗对已签到也生效，这次必然被拒
  sql "UPDATE reservation SET slot_start = DATE_SUB(NOW(), INTERVAL 1 MINUTE) WHERE id = $RID64;" > /dev/null
  C64=$(curl -s -X PUT "$BASE/api/reservations/$RID64/cancel" -H "Authorization: Bearer $TDEMO")
  echo "$C64" | grep -q '"code":0' \
    && ok "已签到的预约不受时间窗限制，可正常取消" \
    || bad "已签到预约取消失败（时间窗误伤了已有能力）→ $C64"
else
  bad "demo 预约失败：$R64"
fi

# 6.5 已过期释放（status=3）的记录不计入配额
# 直接造 3 条 status=3：若被计数，user5 这次取消就会撞上限
sql "INSERT INTO reservation (user_id, seat_id, reserve_date, slot_code, slot_start, slot_end, checkin_deadline, status, source, active_flag, cancel_time) VALUES
     (5,10,'$DATE2','MORNING','$DATE2 08:00:00','$DATE2 12:00:00','$DATE2 08:15:00',3,0,NULL,NULL),
     (5,11,'$DATE2','AFTERNOON','$DATE2 13:00:00','$DATE2 17:00:00','$DATE2 13:15:00',3,0,NULL,NULL),
     (5,12,'$DATE2','EVENING','$DATE2 18:00:00','$DATE2 22:00:00','$DATE2 18:15:00',3,0,NULL,NULL);" > /dev/null
T5B=$(access_of "$(login user5)")
C65=$(cancel_once 11 "$DATE2" AFTERNOON "$T5B")
[ "$C65" = "0" ] && ok "status=3 的超时释放记录不计入取消配额" \
                 || bad "配额口径错误：user5 首次取消返回 code=$C65（期望 0）"

# ---------------------------------------------------------------
title "7. 候补唯一键修复：可重复排队 / 一人一时段只能排一个队"
# 前置夹具：user1 占 seat1、user4 占 seat2 的后天下午场（一人一时段只能占一个座位，所以要两个人）
T1B=$(access_of "$(login user1)")
T4B=$(access_of "$(login user4)")
curl -s -X POST "$BASE/api/reservations" -H "Authorization: Bearer $T1B" -H 'Content-Type: application/json' \
     -d "{\"seatId\":1,\"reserveDate\":\"$DATE3\",\"slotCode\":\"AFTERNOON\"}" > /dev/null
curl -s -X POST "$BASE/api/reservations" -H "Authorization: Bearer $T4B" -H 'Content-Type: application/json' \
     -d "{\"seatId\":2,\"reserveDate\":\"$DATE3\",\"slotCode\":\"AFTERNOON\"}" > /dev/null
ok "夹具就绪：seat1 / seat2 后天下午场已被占用"

T3C=$(access_of "$(login user3)")
WL_BODY_1="{\"seatId\":1,\"reserveDate\":\"$DATE3\",\"slotCode\":\"AFTERNOON\"}"

# 7.1 排队 → 退出 → 立刻重排同一座位同一时段
#     旧版本这里必然失败：历史记录没有 active_flag，永久占住唯一键
JOIN1=$(curl -s -X POST "$BASE/api/waitlist" -H "Authorization: Bearer $T3C" \
        -H 'Content-Type: application/json' -d "$WL_BODY_1")
WID7=$(echo "$JOIN1" | grep -o '"data":[0-9]*' | head -1 | cut -d: -f2)
if [ -n "$WID7" ]; then
  curl -s -X DELETE "$BASE/api/waitlist/$WID7" -H "Authorization: Bearer $T3C" > /dev/null
  JOIN2=$(curl -s -X POST "$BASE/api/waitlist" -H "Authorization: Bearer $T3C" \
          -H 'Content-Type: application/json' -d "$WL_BODY_1")
  echo "$JOIN2" | grep -q '"code":0' \
    && ok "退出候补后立刻重排同一座位同一时段：成功（旧版本必然 40903）" \
    || bad "重排失败，唯一键仍被历史记录占住 → $JOIN2"
else
  bad "user3 首次排队就失败：$JOIN1"
fi

# 7.2 一人一时段只能排一个队：user3 已在 seat1 排队，再排 seat2 必须被拒
JOIN3=$(curl -s -X POST "$BASE/api/waitlist" -H "Authorization: Bearer $T3C" \
        -H 'Content-Type: application/json' \
        -d "{\"seatId\":2,\"reserveDate\":\"$DATE3\",\"slotCode\":\"AFTERNOON\"}")
CODE73=$(echo "$JOIN3" | grep -o '"code":[0-9]*' | head -1 | cut -d: -f2)
[ "$CODE73" = "40908" ] && ok "同一时段排第二个座位被拒（40908）" \
                        || bad "跨座位重复排队未被拦住：code=$CODE73（期望 40908）"

# 7.3 状态与占用标记必须成对：排队中 active_flag=1，已退出 active_flag=NULL
TOT7=$(sql "SELECT COUNT(*) FROM waitlist w JOIN user u ON u.id = w.user_id
            WHERE u.username = 'user3' AND w.seat_id = 1
              AND w.reserve_date = '$DATE3' AND w.slot_code = 'AFTERNOON';")
GOOD7=$(sql "SELECT COUNT(*) FROM waitlist w JOIN user u ON u.id = w.user_id
             WHERE u.username = 'user3' AND w.seat_id = 1
               AND w.reserve_date = '$DATE3' AND w.slot_code = 'AFTERNOON'
               AND ((w.status = 2 AND w.active_flag IS NULL) OR (w.status = 0 AND w.active_flag = 1));")
if [ "$TOT7" = "2" ] && [ "$GOOD7" = "2" ]; then
  ok "历史记录与在队记录共存：2 条数据，退出那条 active_flag=NULL、在队那条=1"
else
  bad "记录数或 active_flag 不正确：total=$TOT7 good=$GOOD7（期望 2 / 2）"
fi

# 7.4 递补成功（status=1）同样要释放唯一键，否则该用户再也排不进这个座位
PROM7=$(sql "SELECT IFNULL(w.active_flag, 'N') FROM waitlist w JOIN user u ON u.id = w.user_id
             WHERE u.username = 'user2' AND w.status = 1 LIMIT 1;")
[ "$PROM7" = "N" ] && ok "第 4 组递补成功的记录 active_flag 已置 NULL" \
                   || bad "递补成功记录仍占用唯一键：active_flag=$PROM7"

# 7.5 并发兜底：同一用户同时发两次排队请求，只能落库一条（靠唯一索引，不靠应用层判断）
T5C=$(access_of "$(login user5)")
for i in 1 2; do
  ( curl -s -X POST "$BASE/api/waitlist" -H "Authorization: Bearer $T5C" \
      -H 'Content-Type: application/json' -d "$WL_BODY_1" > "/tmp/wl7_$i.json" ) &
done
wait
DUP_OK=$(grep -l '"code":0' /tmp/wl7_1.json /tmp/wl7_2.json 2>/dev/null | wc -l | tr -d ' ')
DUP_DB=$(sql "SELECT COUNT(*) FROM waitlist w JOIN user u ON u.id = w.user_id
              WHERE u.username = 'user5' AND w.seat_id = 1
                AND w.reserve_date = '$DATE3' AND w.slot_code = 'AFTERNOON' AND w.active_flag = 1;")
if [ "$DUP_OK" = "1" ] && [ "$DUP_DB" = "1" ]; then
  ok "并发重复排队：接口只成功 1 次，库里只有 1 条在队记录"
else
  bad "并发重复排队异常：接口成功次数=$DUP_OK 库内在队条数=$DUP_DB（期望 1 / 1）"
fi

# ---------------------------------------------------------------
title "8. 登录防爆破：滑动窗口 5 次失败锁 15 分钟"
# 只取业务码：成功为 0，密码错 40103，锁定 40104
login_raw() {
  curl -s -X POST "$BASE/api/auth/login" -H 'Content-Type: application/json' \
       -d "{\"username\":\"$1\",\"password\":\"$2\"}" \
    | grep -o '"code":[0-9]*' | head -1 | cut -d: -f2
}

# 8.1 连错 5 次，5 次都应是「用户名或密码错误」，不是锁定
C81=""
for i in 1 2 3 4 5; do
  C81="$C81 $(login_raw user1 wrong-password)"
done
N81=$(echo "$C81" | tr ' ' '\n' | grep -c '^40103$')
[ "$N81" = "5" ] && ok "连续 5 次密码错误均返回 40103（第 5 次触发锁定但不提前暴露）" \
                  || bad "前 5 次失败返回异常：$C81"

# 8.2 第 6 次即使密码正确也必须被锁拦住
#     顺序反了的话（先验密码后看锁），这里会返回 0 —— 那锁就形同虚设
C82=$(login_raw user1 123456)
[ "$C82" = "40104" ] && ok "锁定期间正确密码也登不进去（40104），说明锁在 BCrypt 之前" \
                     || bad "锁定未生效：正确密码返回 code=$C82（期望 40104）"

# 8.3 锁的 TTL 必须是 15 分钟
TTL83=$("$REDIS_CLI" TTL "auth:login:lock:user1" 2>/dev/null | tr -d '\r')
if [ "$TTL83" -gt 890 ] 2>/dev/null && [ "$TTL83" -le 900 ] 2>/dev/null; then
  ok "锁定时长正确：lock key 剩余 ${TTL83}s（15 分钟）"
else
  bad "锁定时长异常：TTL=${TTL83}s（期望 890~900）"
fi

# 8.4 手动解锁后应当立刻能登（TTL 到期走的是同一路径）
"$REDIS_CLI" DEL "auth:login:lock:user1" > /dev/null
C84=$(login_raw user1 123456)
[ "$C84" = "0" ] && ok "解锁后正确密码登录成功" || bad "解锁后仍登录失败：code=$C84"

# 8.5 成功必须清零：错 2 次 → 登录成功 → 再错 4 次，第 4 次仍不该锁
#     没清零的话累计已是 6 次，第 3 次就会 40104
login_raw user1 wrong-password > /dev/null
login_raw user1 wrong-password > /dev/null
OK85=$(login_raw user1 123456)
C85=""
for i in 1 2 3 4; do C85=$(login_raw user1 wrong-password); done
if [ "$OK85" = "0" ] && [ "$C85" = "40103" ]; then
  ok "登录成功清零计数：中途成功一次后，再错 4 次仍未触发锁定"
else
  bad "成功未清零：登录返回 $OK85，再错 4 次返回 $C85（期望 0 / 40103）"
fi

# 8.6 不存在的用户名同样计数、同样锁定
#     否则「是否被锁」就成了账号是否存在的探测器
for i in 1 2 3 4 5; do login_raw ghost_user wrong-password > /dev/null; done
C86=$(login_raw ghost_user wrong-password)
[ "$C86" = "40104" ] && ok "不存在的用户名也照样锁定（40104），无法据此判断账号是否存在" \
                     || bad "幽灵账号未锁定：code=$C86（期望 40104）"

# 8.7 必须是滑动窗口，不是累计计数
#     做法：错 3 次，把这 3 条记录的 score 改到 20 分钟前（滑出窗口），再错 2 次
#     若实现是 INCR 累计，此刻正好 5 次会被锁；滑动窗口则只看得到 2 次
for i in 1 2 3; do login_raw user5 wrong-password > /dev/null; done
K87="auth:login:fail:user5"
OLD87=$(( $(date +%s) * 1000 - 1200000 ))
for m in $("$REDIS_CLI" ZRANGE "$K87" 0 -1 2>/dev/null | tr -d '\r'); do
  "$REDIS_CLI" ZADD "$K87" "$OLD87" "$m" > /dev/null
done
C87A=$(login_raw user5 wrong-password)
C87B=$(login_raw user5 wrong-password)
if [ "$C87A" = "40103" ] && [ "$C87B" = "40103" ]; then
  ok "滑动窗口生效：窗口外的失败被剔除，累计 5 次也不会误锁"
else
  bad "窗口未滑动（像固定计数）：$C87A / $C87B（期望 40103 / 40103）"
fi

# ---------------------------------------------------------------
title "9. 候补超时自动放弃（距开课不足 30 分钟）"
WQ="delay:waitlist:expire"

# 9.1 已过有效期的时段不允许排队
#     今天上午场的有效期截止 07:30，白天跑必然被拒；先造一条占用，否则会先报「座位空闲」
sql "INSERT INTO reservation (user_id, seat_id, reserve_date, slot_code, slot_start, slot_end, checkin_deadline, status, source, active_flag)
     VALUES (2, 1, '$TODAY', 'MORNING', '$TODAY 08:00:00', '$TODAY 12:00:00', '$TODAY 08:15:00', 0, 0, 1);" > /dev/null
T3D=$(access_of "$(login user3)")
WL91=$(curl -s -X POST "$BASE/api/waitlist" -H "Authorization: Bearer $T3D" \
       -H 'Content-Type: application/json' \
       -d "{\"seatId\":1,\"reserveDate\":\"$TODAY\",\"slotCode\":\"MORNING\"}")
CODE91=$(echo "$WL91" | grep -o '"code":[0-9]*' | head -1 | cut -d: -f2)
[ "$CODE91" = "40000" ] && ok "已过有效期的时段禁止排队（40000）" \
                        || bad "过期时段仍允许排队：code=$CODE91 → $WL91"

# 9.2 过期排队记录被延迟队列置为「超时放弃」
#     直接造一条 status=0 的过期记录（join 已挡住这种数据，这里模拟历史残留/异常数据）
sql "INSERT INTO waitlist (user_id, seat_id, reserve_date, slot_code, status, active_flag)
     VALUES (6, 6, '$TODAY', 'MORNING', 0, 1);" > /dev/null
WID92=$(sql "SELECT id FROM waitlist WHERE user_id = 6 AND seat_id = 6
             AND reserve_date = '$TODAY' AND slot_code = 'MORNING' ORDER BY id DESC LIMIT 1;")
NOW92=$(( $(date +%s) * 1000 ))
"$REDIS_CLI" ZADD "$WQ" "$NOW92" "$WID92" > /dev/null
sleep 2
ST92=$(sql "SELECT CONCAT(status, '/', IFNULL(active_flag, 'N')) FROM waitlist WHERE id = $WID92;")
if [ "$ST92" = "4/N" ]; then
  ok "到期的排队记录被置为 status=4 且 active_flag=NULL（唯一键已释放）"
else
  bad "超时放弃未生效：status/active_flag=$ST92（期望 4/N）"
fi

# 9.3 未到期的排队不能被误杀：user3 在第 7 组排的是后天下午场
ST93=$(sql "SELECT w.status FROM waitlist w JOIN user u ON u.id = w.user_id
            WHERE u.username = 'user3' AND w.seat_id = 1
              AND w.reserve_date = '$DATE3' AND w.slot_code = 'AFTERNOON' AND w.status = 0 LIMIT 1;")
[ "$ST93" = "0" ] && ok "未来时段的排队仍是排队中，没有被兜底扫描误清" \
                  || bad "未到期记录被误处理：status=$ST93（期望 0）"

# 9.4 排队时确实投递了过期任务（事务提交后入队）
WID94=$(sql "SELECT w.id FROM waitlist w JOIN user u ON u.id = w.user_id
             WHERE u.username = 'user3' AND w.seat_id = 1
               AND w.reserve_date = '$DATE3' AND w.slot_code = 'AFTERNOON' AND w.status = 0 LIMIT 1;")
SC94=$("$REDIS_CLI" ZSCORE "$WQ" "$WID94" 2>/dev/null | tr -d '\r')
[ -n "$SC94" ] && ok "排队记录已写入候补延迟队列（waitId=$WID94）" \
               || bad "排队未投递过期任务：waitId=$WID94 在 $WQ 中查不到"

# 9.5 递补成功后必须出队，否则到期时会对着一条已经是预约的记录白跑
WID95=$(sql "SELECT w.id FROM waitlist w JOIN user u ON u.id = w.user_id
             WHERE u.username = 'user2' AND w.status = 1 LIMIT 1;")
SC95=$("$REDIS_CLI" ZSCORE "$WQ" "$WID95" 2>/dev/null | tr -d '\r')
[ -z "$SC95" ] && ok "递补成功（status=1）后已从候补延迟队列移除" \
               || bad "递补成功的记录仍留在延迟队列：waitId=$WID95"

# ---------------------------------------------------------------
echo ""
echo "==================== 结果 ===================="
echo "PASS: $PASS    FAIL: $FAIL"
[ "$FAIL" = "0" ] && exit 0 || exit 1
