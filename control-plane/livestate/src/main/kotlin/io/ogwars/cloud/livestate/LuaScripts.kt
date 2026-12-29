package io.ogwars.cloud.livestate

/** Atomic multi-key operations; every script runs as one Valkey command. */
internal object LuaScripts {
    /**
     * KEYS: record, all-set, group-set. ARGV: data, ttl ms, member, record key prefix, alone ("1" or "0"). Returns 1 if
     * created. With alone, refuses while the group has a live server (a STATIC volume mounts once), reading members by
     * id, which only a cluster would refuse, and pruning those whose record expired.
     */
    const val CREATE = """
        if redis.call('EXISTS', KEYS[1]) == 1 then return 0 end
        if ARGV[5] == '1' then
            for _, id in ipairs(redis.call('SMEMBERS', KEYS[3])) do
                if redis.call('EXISTS', ARGV[4] .. id) == 1 then return 0 end
                redis.call('SREM', KEYS[3], id)
            end
        end
        redis.call('HSET', KEYS[1], 'rev', 1, 'data', ARGV[1])
        redis.call('PEXPIRE', KEYS[1], ARGV[2])
        redis.call('SADD', KEYS[2], ARGV[3])
        redis.call('SADD', KEYS[3], ARGV[3])
        return 1
    """

    /** KEYS: problem. ARGV: since, detail, ttl ms. A problem that stands already keeps its since. */
    const val REPORT_PROBLEM = """
        redis.call('HSETNX', KEYS[1], 'since', ARGV[1])
        redis.call('HSET', KEYS[1], 'detail', ARGV[2])
        redis.call('PEXPIRE', KEYS[1], ARGV[3])
        return 1
    """

    /**
     * KEYS: record, then what points to it and lives as long. ARGV: expected revision, data, ttl ms. Returns 1 if
     * replaced.
     */
    const val COMPARE_AND_SET = """
        local rev = redis.call('HGET', KEYS[1], 'rev')
        if not rev or tonumber(rev) ~= tonumber(ARGV[1]) then return 0 end
        redis.call('HSET', KEYS[1], 'rev', tonumber(rev) + 1, 'data', ARGV[2])
        for _, key in ipairs(KEYS) do redis.call('PEXPIRE', key, ARGV[3]) end
        return 1
    """

    /** KEYS: index, record. ARGV: member. Drops a member whose record is gone, unless it came back meanwhile. */
    const val PRUNE = """
        if redis.call('EXISTS', KEYS[2]) == 1 then return 0 end
        return redis.call('SREM', KEYS[1], ARGV[1])
    """

    /**
     * KEYS: session, name index, online set. ARGV: data, ttl ms, uuid, "1" to only create. Creates or replaces;
     * returns the data it replaced, or false when there was none. When only creating, an existing session stays.
     */
    const val PUT_SESSION = """
        local rev = redis.call('HGET', KEYS[1], 'rev')
        local former = redis.call('HGET', KEYS[1], 'data')
        if rev and ARGV[4] == '1' then return former end
        local next = 1
        if rev then next = tonumber(rev) + 1 end
        redis.call('HSET', KEYS[1], 'rev', next, 'data', ARGV[1])
        redis.call('PEXPIRE', KEYS[1], ARGV[2])
        redis.call('SET', KEYS[2], ARGV[3], 'PX', ARGV[2])
        redis.call('SADD', KEYS[3], ARGV[3])
        return former
    """

    /**
     * KEYS: session, online set, name index if known. ARGV: expected revision, uuid. Returns 1 if removed; a
     * reconnect that replaced the session in between (new revision) is kept. Leaves a name index that
     * now belongs to someone else.
     */
    const val REMOVE_SESSION = """
        local rev = redis.call('HGET', KEYS[1], 'rev')
        if not rev or tonumber(rev) ~= tonumber(ARGV[1]) then return 0 end
        redis.call('DEL', KEYS[1])
        redis.call('SREM', KEYS[2], ARGV[2])
        if KEYS[3] and redis.call('GET', KEYS[3]) == ARGV[2] then redis.call('DEL', KEYS[3]) end
        return 1
    """

    /**
     * KEYS: a sorted set by time (crash failures, load samples). ARGV: score (ms), member, window ms. Adds, trims to
     * the window and refreshes the ttl.
     */
    const val RECORD_IN_WINDOW = """
        redis.call('ZADD', KEYS[1], ARGV[1], ARGV[2])
        redis.call('ZREMRANGEBYSCORE', KEYS[1], '-inf', tonumber(ARGV[1]) - tonumber(ARGV[3]))
        redis.call('PEXPIRE', KEYS[1], ARGV[3])
        return redis.call('ZCARD', KEYS[1])
    """

    /**
     * KEYS: a sorted set by time (chat). ARGV: now (ms), window ms, the most members, then score and member of each new
     * one. Adds them, forgets what is older than the window or too much, and refreshes the ttl.
     */
    const val REMEMBER = """
        for i = 4, #ARGV, 2 do redis.call('ZADD', KEYS[1], ARGV[i], ARGV[i + 1]) end
        redis.call('ZREMRANGEBYSCORE', KEYS[1], '-inf', tonumber(ARGV[1]) - tonumber(ARGV[2]))
        redis.call('ZREMRANGEBYRANK', KEYS[1], 0, -1 - tonumber(ARGV[3]))
        redis.call('PEXPIRE', KEYS[1], ARGV[2])
        return 1
    """

    /**
     * KEYS: read model. ARGV: "1" if a copy is expected, the expected bytes, "1" to write (else delete), the new
     * bytes, ttl ms or "0". Returns 1 if the stored copy was the expected one and got replaced.
     */
    const val REPLACE_READ_MODEL = """
        local current = redis.call('GET', KEYS[1])
        if ARGV[1] == '1' then
            if current ~= ARGV[2] then return 0 end
        elseif current then
            return 0
        end
        if ARGV[3] == '1' then redis.call('SET', KEYS[1], ARGV[4]) else redis.call('DEL', KEYS[1]) end
        if ARGV[5] ~= '0' then redis.call('PEXPIRE', KEYS[1], ARGV[5]) end
        return 1
    """

    /** KEYS: lock. ARGV: token. Returns 1 if released by its owner. */
    const val RELEASE_LOCK = """
        if redis.call('GET', KEYS[1]) == ARGV[1] then return redis.call('DEL', KEYS[1]) end
        return 0
    """

    /**
     * KEYS: bucket. ARGV: capacity, refill per minute, now ms. Returns the milliseconds to wait, 0 when a token was
     * taken. The bucket expires once it would be full again (D-0086). Callers' clocks differ, and one that is behind
     * must not set the bucket's back, or the time between them would refill it again.
     */
    const val TOKEN_BUCKET = """
        local capacity = tonumber(ARGV[1])
        local rate = tonumber(ARGV[2]) / 60000
        local now = tonumber(ARGV[3])
        local state = redis.call('HMGET', KEYS[1], 'tokens', 'at')
        local tokens = tonumber(state[1]) or capacity
        local at = tonumber(state[2]) or now
        tokens = math.min(capacity, tokens + math.max(0, now - at) * rate)
        local wait = 0
        if tokens >= 1 then tokens = tokens - 1 else wait = math.ceil((1 - tokens) / rate) end
        redis.call('HSET', KEYS[1], 'tokens', tostring(tokens), 'at', math.max(at, now))
        redis.call('PEXPIRE', KEYS[1], math.ceil(capacity / rate))
        return wait
    """
}
