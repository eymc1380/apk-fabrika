package com.erhan.kelimekovasi;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Kelime Kovası sunucu oyun motoru (thread-safe).
 * Kurallar ve puanlama mantığı engine.js ile birebir uyumludur.
 */
public class GameRoomEngine {
    public static final Locale TR_LOCALE = new Locale("tr", "TR");
    public static final List<String> TR_ALPHABET = Arrays.asList(
        "A", "B", "C", "Ç", "D", "E", "F", "G", "Ğ", "H",
        "I", "İ", "J", "K", "L", "M", "N", "O", "Ö", "P",
        "R", "S", "Ş", "T", "U", "Ü", "V", "Y", "Z"
    );
    private static final Set<String> TR_SET = new HashSet<>(TR_ALPHABET);

    public static class WordEntry {
        public String hint;
        public String word;
        public boolean custom;
        public String addedBy;
    }

    public static class Rules {
        public int startingScore = 100;
        public int letterValue = 2;
        public int correctLetterCost = 1;
        public int wrongLetterPenalty = 2;
        public int wrongGuessPenalty = 5;
        public int wordCount = 10;
        public int maxWrongGuessesPerWord = 2;
        public int turnSeconds = 30;
        public boolean allowNegativeScore = false;
    }

    public static class Player {
        public String id;
        public String name;
        public boolean isHost;
        public boolean isBot;
        public int score;
        public int wordsSolved;
        public int lettersHit;
        public int lettersMissed;
        public int wrongGuesses;
        public int tabelaBonus;
        public boolean connected = true;
        public long lastSeenAt = System.currentTimeMillis();
    }

    public static class TriedLetter {
        public String letter;
        public boolean hit;
        public String byId;
        public String byName;
        public int openedCount;
    }

    public static class RoundState {
        public String hint;
        public String[] chars;
        public boolean[] revealed;
        public int totalLetters;
        public int unrevealedCount;
        public int startingPoints;
        public int currentPoints;
        public final List<TriedLetter> triedLetters = new ArrayList<>();
        public final Map<String, Integer> wrongGuessesThisWord = new HashMap<>();
        public int consecutivePasses = 0;
        public String currentTurnPlayerId;
        public long turnStartedAt;
        public long turnDeadlineAt;
        public String outcome;
        public String winnerId;
        public String winnerName;
        public int pointsWon;
    }

    public static class RoundHistoryItem {
        public int roundNumber;
        public boolean isTieBreaker;
        public String hint;
        public String word;
        public int startingPoints;
        public String outcome;
        public String winnerId;
        public String winnerName;
        public int pointsWon;
        public int tabelaAfter;
    }

    public static class GameEvent {
        public int id;
        public long ts;
        public String type;
        public String text;
    }

    public final String roomId;
    public final String roomName;
    public final String hostId;
    public Rules rules;
    public String phase = "lobby"; // lobby | playing | round_end | finished
    public int version = 1;
    public long createdAt = System.currentTimeMillis();
    public long updatedAt = System.currentTimeMillis();

    private final List<WordEntry> wordBank = new ArrayList<>();
    private final Set<String> selectedCategories = new HashSet<>();
    public final List<Player> players = new ArrayList<>();
    public int tabela;
    public int initialTabela;
    public int tabelaAwarded = 0;
    public int roundNumber = 0;
    public int totalRounds = 10;
    public boolean isTieBreaker = false;
    public int tieBreakerCount = 0;
    private List<String> eligibleTurnPlayerIds = null;
    private final List<WordEntry> deck = new ArrayList<>();
    private WordEntry currentWord = null;
    private RoundState roundState = null;
    private final List<RoundHistoryItem> roundHistory = new ArrayList<>();
    private final List<GameEvent> events = new ArrayList<>();
    private final List<String> winners = new ArrayList<>();
    private final Random rng = new Random();

    public GameRoomEngine(String roomName, String hostId, JSONObject rulesJson, JSONArray wordsArr) {
        this.roomId = "ODA-" + (1000 + rng.nextInt(9000));
        String cleanName = cleanHint(roomName);
        this.roomName = cleanName.isEmpty() ? "Kelime Kovası Odası" : cleanName;
        this.hostId = (hostId == null || hostId.isEmpty()) ? "host_1" : hostId;
        this.rules = parseRules(rulesJson);
        this.tabela = 0;
        this.initialTabela = 0;
        this.totalRounds = this.rules.wordCount;
        loadWordBank(wordsArr);
    }

    public static String trUpper(String s) {
        if (s == null) return "";
        String t = s.replace("I\u0307", "İ").replace("i\u0307", "İ")
            .replace("i", "İ").replace("ı", "I");
        t = t.toUpperCase(TR_LOCALE);
        return t.replaceAll("\\s+", " ").trim();
    }

    public static String cleanHint(String s) {
        if (s == null) return "";
        return s.replaceAll("\\s+", " ").trim();
    }

    public static JSONObject validateWordEntry(String rawHint, String rawWord) {
        JSONObject res = new JSONObject();
        try {
            String h = cleanHint(rawHint);
            String w = trUpper(rawWord);
            if (h.length() < 2 || h.length() > 40) {
                res.put("ok", false);
                res.put("error", "İpucu 2 ile 40 karakter arasında olmalıdır.");
                return res;
            }
            if (w.isEmpty()) {
                res.put("ok", false);
                res.put("error", "Kelime boş bırakılamaz.");
                return res;
            }
            int letterCount = 0;
            Set<String> distinct = new HashSet<>();
            for (int i = 0; i < w.length(); i++) {
                String ch = w.substring(i, i + 1);
                if (" ".equals(ch)) continue;
                if (!TR_SET.contains(ch)) {
                    res.put("ok", false);
                    res.put("error", "Kelime yalnızca Türkçe harflerden oluşmalıdır (\"" + ch + "\" geçersiz).");
                    return res;
                }
                letterCount++;
                distinct.add(ch);
            }
            if (letterCount < 3 || letterCount > 20) {
                res.put("ok", false);
                res.put("error", "Kelime en az 3, en fazla 20 harf olmalıdır.");
                return res;
            }
            if (distinct.size() < 2) {
                res.put("ok", false);
                res.put("error", "Kelime en az 2 farklı harf içermelidir.");
                return res;
            }
            res.put("ok", true);
            res.put("hint", h);
            res.put("word", w);
            res.put("letterCount", letterCount);
        } catch (Exception ignored) { }
        return res;
    }

    private static int clamp(int val, int min, int max) {
        return Math.max(min, Math.min(max, val));
    }

    private static Rules parseRules(JSONObject o) {
        Rules r = new Rules();
        if (o == null) return r;
        r.startingScore = clamp(o.optInt("startingScore", 100), 0, 1000);
        r.letterValue = clamp(o.optInt("letterValue", 2), 1, 20);
        r.correctLetterCost = clamp(o.optInt("correctLetterCost", 1), 0, 10);
        r.wrongLetterPenalty = clamp(o.optInt("wrongLetterPenalty", 2), 0, 20);
        r.wrongGuessPenalty = clamp(o.optInt("wrongGuessPenalty", 5), 0, 50);
        r.wordCount = clamp(o.optInt("wordCount", 10), 1, 50);
        r.maxWrongGuessesPerWord = clamp(o.optInt("maxWrongGuessesPerWord", 2), 1, 10);
        r.turnSeconds = clamp(o.optInt("turnSeconds", 30), 0, 120);
        r.allowNegativeScore = o.optBoolean("allowNegativeScore", false);
        return r;
    }

    private static String safeStr(JSONObject o, String key, String def) {
        return (o == null || o.isNull(key)) ? def : o.optString(key, def);
    }

    private void loadWordBank(JSONArray arr) {
        Map<String, WordEntry> map = new LinkedHashMap<>();
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject item = arr.optJSONObject(i);
                if (item == null) continue;
                JSONObject v = validateWordEntry(safeStr(item, "hint", ""), safeStr(item, "word", ""));
                if (!v.optBoolean("ok", false)) continue;
                WordEntry we = new WordEntry();
                we.hint = v.optString("hint");
                we.word = v.optString("word");
                we.custom = item.optBoolean("custom", false);
                we.addedBy = safeStr(item, "addedBy", "");
                map.put(we.word, we);
            }
        }
        wordBank.clear();
        wordBank.addAll(map.values());
    }

    private void touch(String msg, String type) {
        version += 1;
        updatedAt = System.currentTimeMillis();
        if (msg != null && !msg.isEmpty()) {
            GameEvent ev = new GameEvent();
            ev.id = version;
            ev.ts = updatedAt;
            ev.type = type != null ? type : "info";
            ev.text = msg;
            events.add(0, ev);
            while (events.size() > 30) events.remove(events.size() - 1);
        }
    }

    private void applyScoreDelta(Player p, int delta) {
        int next = p.score + delta;
        p.score = (!rules.allowNegativeScore && next < 0) ? 0 : next;
    }

    // Oyuncudan Tabela'ya puan aktarır (puan 0'ın altına düşemez; sadece gerçekten düşen miktar Tabela'ya geçer).
    private int payToTabela(Player p, int amount) {
        int due = Math.max(0, amount);
        int paid = rules.allowNegativeScore ? due : Math.min(due, Math.max(0, p.score));
        p.score -= paid;
        tabela += paid;
        if (roundState != null) roundState.currentPoints = tabela;
        return paid;
    }

    private Player findPlayer(String playerId) {
        if (playerId == null) return null;
        for (Player p : players) {
            if (playerId.equals(p.id)) return p;
        }
        return null;
    }

    public synchronized JSONObject addOrReconnectPlayer(String id, String rawName, boolean isHost) {
        JSONObject res = new JSONObject();
        try {
            String cleanId = id == null ? "" : id.trim();
            String cleanName = cleanHint(rawName);
            if (cleanId.isEmpty() || cleanName.isEmpty()) {
                res.put("ok", false);
                res.put("error", "Oyuncu adı boş olamaz.");
                return res;
            }
            if (cleanName.length() > 20) cleanName = cleanName.substring(0, 20);

            Player existing = findPlayer(cleanId);
            if (existing != null) {
                existing.name = cleanName;
                existing.connected = true;
                existing.lastSeenAt = System.currentTimeMillis();
                touch(cleanName + " odaya yeniden bağlandı.", "join");
                res.put("ok", true);
                res.put("reconnected", true);
                return res;
            }
            if (!"lobby".equals(phase)) {
                res.put("ok", false);
                res.put("error", "Oyun şu an devam ediyor; yeni oyuncu lobi aşamasında katılabilir.");
                return res;
            }
            if (players.size() >= 12) {
                res.put("ok", false);
                res.put("error", "Oda dolu (en fazla 12 oyuncu).");
                return res;
            }

            String finalName = cleanName;
            for (Player p : players) {
                if (trUpper(p.name).equals(trUpper(finalName))) {
                    finalName = cleanName.substring(0, Math.min(17, cleanName.length())) + " #" + (players.size() + 1);
                    break;
                }
            }
            Player np = new Player();
            np.id = cleanId;
            np.name = finalName;
            np.isHost = isHost || cleanId.equals(hostId);
            np.score = rules.startingScore;
            np.connected = true;
            np.lastSeenAt = System.currentTimeMillis();
            players.add(np);
            touch(finalName + " odaya katıldı.", "join");
            res.put("ok", true);
            res.put("reconnected", false);
        } catch (Exception ignored) { }
        return res;
    }

    public synchronized JSONObject removePlayer(String playerId) {
        JSONObject res = new JSONObject();
        try {
            int idx = -1;
            for (int i = 0; i < players.size(); i++) {
                if (players.get(i).id.equals(playerId)) {
                    idx = i;
                    break;
                }
            }
            if (idx == -1) {
                res.put("ok", false);
                res.put("error", "Oyuncu bulunamadı.");
                return res;
            }
            Player rem = players.get(idx);
            if (rem.isHost) {
                res.put("ok", false);
                res.put("error", "Oda kurucusu çıkarılamaz.");
                return res;
            }
            players.remove(idx);
            if (eligibleTurnPlayerIds != null) {
                eligibleTurnPlayerIds.remove(playerId);
            }
            if ("playing".equals(phase) && roundState != null) {
                if (playerId.equals(roundState.currentTurnPlayerId)) {
                    advanceTurn();
                }
                if (getTurnOrderPlayers().isEmpty()) {
                    finishMatchNow();
                }
            }
            touch(rem.name + " odadan ayrıldı.", "leave");
            res.put("ok", true);
        } catch (Exception ignored) { }
        return res;
    }

    public synchronized void heartbeat(String playerId) {
        Player p = findPlayer(playerId);
        if (p != null) {
            p.lastSeenAt = System.currentTimeMillis();
            p.connected = true;
        }
    }

    public synchronized JSONObject addWordToPool(String hint, String word, String addedBy) {
        JSONObject v = validateWordEntry(hint, word);
        if (!v.optBoolean("ok", false)) return v;
        String wUpper = v.optString("word");
        for (WordEntry we : wordBank) {
            if (we.word.equals(wUpper)) {
                JSONObject err = new JSONObject();
                try {
                    err.put("ok", false);
                    err.put("error", "\"" + wUpper + "\" zaten kelime havuzunda mevcut (" + we.hint + ").");
                } catch (Exception ignored) { }
                return err;
            }
        }
        WordEntry entry = new WordEntry();
        entry.hint = v.optString("hint");
        entry.word = wUpper;
        entry.custom = true;
        entry.addedBy = addedBy == null ? "" : addedBy;
        wordBank.add(entry);
        if ("lobby".equals(phase) || "playing".equals(phase)) {
            deck.add(entry);
        }
        touch("Yeni kelime eklendi: " + entry.hint + " (" + v.optInt("letterCount") + " harf)", "word");
        return v;
    }

    public synchronized JSONObject setSelectedCategories(JSONArray cats) {
        JSONObject res = new JSONObject();
        try {
            if (!"lobby".equals(phase)) {
                res.put("ok", false);
                res.put("error", "Kategoriler yalnızca lobi aşamasında değiştirilebilir.");
                return res;
            }
            selectedCategories.clear();
            if (cats != null) {
                for (int i = 0; i < cats.length(); i++) {
                    String c = cats.optString(i, "").trim();
                    if (!c.isEmpty()) selectedCategories.add(c);
                }
            }
            touch("Kelime kategorileri güncellendi.", "rules");
            res.put("ok", true);
        } catch (Exception ignored) { }
        return res;
    }

    private List<Player> getTurnOrderPlayers() {
        if (eligibleTurnPlayerIds != null && !eligibleTurnPlayerIds.isEmpty()) {
            Set<String> set = new HashSet<>(eligibleTurnPlayerIds);
            List<Player> out = new ArrayList<>();
            for (Player p : players) {
                if (set.contains(p.id)) out.add(p);
            }
            return out;
        }
        return players;
    }

    public synchronized JSONObject startMatch() {
        JSONObject res = new JSONObject();
        try {
            if (players.isEmpty()) {
                res.put("ok", false);
                res.put("error", "Başlamak için en az 1 oyuncu gereklidir.");
                return res;
            }
            List<WordEntry> pool = new ArrayList<>();
            for (WordEntry w : wordBank) {
                if (selectedCategories.isEmpty() || selectedCategories.contains(w.hint)) {
                    pool.add(w);
                }
            }
            if (pool.isEmpty()) pool.addAll(wordBank);
            if (pool.isEmpty()) {
                res.put("ok", false);
                res.put("error", "Kelime havuzunda hiç kelime yok!");
                return res;
            }
            Collections.shuffle(pool, rng);
            deck.clear();
            deck.addAll(pool);

            tabela = 0;
            initialTabela = 0;
            roundNumber = 0;
            totalRounds = Math.min(rules.wordCount, deck.size());
            isTieBreaker = false;
            tieBreakerCount = 0;
            eligibleTurnPlayerIds = null;
            roundHistory.clear();
            winners.clear();
            tabelaAwarded = 0;

            for (Player p : players) {
                p.score = rules.startingScore;
                p.wordsSolved = 0;
                p.lettersHit = 0;
                p.lettersMissed = 0;
                p.wrongGuesses = 0;
                p.tabelaBonus = 0;
            }
            return beginNextWord();
        } catch (Exception ignored) { }
        return res;
    }

    private JSONObject beginNextWord() {
        JSONObject res = new JSONObject();
        try {
            if (deck.isEmpty()) {
                return finishMatchNow();
            }
            WordEntry nextEntry = deck.remove(0);
            roundNumber += 1;
            currentWord = nextEntry;

            int len = nextEntry.word.length();
            String[] chars = new String[len];
            boolean[] revealed = new boolean[len];
            int unrevealed = 0;
            for (int i = 0; i < len; i++) {
                chars[i] = nextEntry.word.substring(i, i + 1);
                boolean isSp = " ".equals(chars[i]);
                revealed[i] = isSp;
                if (!isSp) unrevealed++;
            }

            List<Player> order = getTurnOrderPlayers();
            Player starter = order.get((roundNumber - 1) % order.size());

            RoundState rs = new RoundState();
            rs.hint = nextEntry.hint;
            rs.chars = chars;
            rs.revealed = revealed;
            rs.totalLetters = unrevealed;
            rs.unrevealedCount = unrevealed;
            // Tabela: devreden puan + kelime başlangıç değeri (kapalı harf × letterValue)
            tabela += unrevealed * rules.letterValue;
            initialTabela = tabela;
            rs.startingPoints = tabela;
            rs.currentPoints = tabela;
            rs.currentTurnPlayerId = starter.id;
            rs.turnStartedAt = System.currentTimeMillis();
            rs.turnDeadlineAt = rules.turnSeconds > 0 ? rs.turnStartedAt + rules.turnSeconds * 1000L : 0L;

            roundState = rs;
            phase = "playing";

            String label = isTieBreaker ? "ALTIN KELİME (Uzatma)" : (roundNumber + ". Kelime");
            touch(label + " başladı! İpucu: " + nextEntry.hint + " (" + unrevealed + " harf, Tabela: " + rs.startingPoints + " puan). Sıra: " + starter.name, "round_start");
            res.put("ok", true);
        } catch (Exception ignored) { }
        return res;
    }

    private Player advanceTurn() {
        List<Player> order = getTurnOrderPlayers();
        if (roundState == null || order.isEmpty()) return null;
        int curIdx = -1;
        for (int i = 0; i < order.size(); i++) {
            if (order.get(i).id.equals(roundState.currentTurnPlayerId)) {
                curIdx = i;
                break;
            }
        }
        int nextIdx = curIdx == -1 ? 0 : (curIdx + 1) % order.size();
        Player nextP = order.get(nextIdx);
        roundState.currentTurnPlayerId = nextP.id;
        roundState.turnStartedAt = System.currentTimeMillis();
        roundState.turnDeadlineAt = rules.turnSeconds > 0 ? roundState.turnStartedAt + rules.turnSeconds * 1000L : 0L;
        return nextP;
    }

    private void endRound(String outcome, Player winner, int pointsWon, String logText) {
        RoundState rs = roundState;
        rs.outcome = outcome;
        rs.winnerId = winner != null ? winner.id : null;
        rs.winnerName = winner != null ? winner.name : null;
        rs.pointsWon = pointsWon;
        Arrays.fill(rs.revealed, true);
        rs.unrevealedCount = 0;
        rs.currentPoints = 0;
        rs.turnDeadlineAt = 0L;

        RoundHistoryItem hi = new RoundHistoryItem();
        hi.roundNumber = roundNumber;
        hi.isTieBreaker = isTieBreaker;
        hi.hint = currentWord.hint;
        hi.word = currentWord.word;
        hi.startingPoints = rs.startingPoints;
        hi.outcome = outcome;
        hi.winnerId = rs.winnerId;
        hi.winnerName = rs.winnerName;
        hi.pointsWon = pointsWon;
        hi.tabelaAfter = tabela;
        roundHistory.add(hi);

        phase = "round_end";
        touch(logText, "solved".equals(outcome) ? "win" : "round_end");
    }

    private boolean checkAllExhaustedWhenLastLetter() {
        RoundState rs = roundState;
        if (rs == null || rs.unrevealedCount > 1) return false;
        List<Player> order = getTurnOrderPlayers();
        for (Player p : order) {
            Integer used = rs.wrongGuessesThisWord.get(p.id);
            if ((used == null ? 0 : used) < rules.maxWrongGuessesPerWord) {
                return false;
            }
        }
        endRound("exhausted", null, 0, "Son harf kaldı ve tüm oyuncuların tahmin hakkı doldu. Cevap: " + currentWord.word);
        return true;
    }

    public synchronized JSONObject pickLetter(String playerId, String rawLetter) {
        JSONObject res = new JSONObject();
        try {
            if (!"playing".equals(phase) || roundState == null) {
                res.put("ok", false);
                res.put("error", "Aktif bir kelime turu yok.");
                return res;
            }
            RoundState rs = roundState;
            if (!rs.currentTurnPlayerId.equals(playerId)) {
                res.put("ok", false);
                res.put("error", "Şu an sıra sizde değil.");
                return res;
            }
            Player player = findPlayer(playerId);
            if (player == null) {
                res.put("ok", false);
                res.put("error", "Oyuncu bulunamadı.");
                return res;
            }
            String letter = trUpper(rawLetter);
            if (letter.length() != 1 || !TR_SET.contains(letter)) {
                res.put("ok", false);
                res.put("error", "Geçerli bir Türkçe harf seçin.");
                return res;
            }
            if (rs.unrevealedCount <= 1) {
                res.put("ok", false);
                res.put("error", "Son 1 harf kaldığı için artık harf alınamaz, Tahmin Et veya Pas kullanın.");
                return res;
            }
            for (TriedLetter tl : rs.triedLetters) {
                if (tl.letter.equals(letter)) {
                    res.put("ok", false);
                    res.put("error", letter + " harfi zaten seçildi.");
                    return res;
                }
            }

            rs.consecutivePasses = 0;
            int opened = 0;
            for (int i = 0; i < rs.chars.length; i++) {
                if (!rs.revealed[i] && rs.chars[i].equals(letter)) {
                    rs.revealed[i] = true;
                    opened++;
                }
            }
            boolean hit = opened > 0;
            TriedLetter tl = new TriedLetter();
            tl.letter = letter;
            tl.hit = hit;
            tl.byId = player.id;
            tl.byName = player.name;
            tl.openedCount = opened;
            rs.triedLetters.add(tl);

            if (hit) {
                player.lettersHit += 1;
                payToTabela(player, rules.correctLetterCost);

                int unrev = 0;
                for (boolean r : rs.revealed) if (!r) unrev++;
                rs.unrevealedCount = unrev;

                if (unrev == 0) {
                    endRound("all_revealed", null, 0, player.name + " \"" + letter + "\" harfini açtı ve tüm harfler tamamlandı! Puan verilmedi. Cevap: " + currentWord.word);
                    res.put("ok", true);
                    res.put("hit", true);
                    res.put("openedCount", opened);
                    res.put("roundEnded", true);
                    return res;
                }

                rs.turnStartedAt = System.currentTimeMillis();
                rs.turnDeadlineAt = rules.turnSeconds > 0 ? rs.turnStartedAt + rules.turnSeconds * 1000L : 0L;

                if (!checkAllExhaustedWhenLastLetter()) {
                    touch(player.name + " \"" + letter + "\" harfini buldu (" + opened + " kutu açıldı). Tabela: " + tabela + "p. Sıra devam ediyor!", "letter_hit");
                }
                res.put("ok", true);
                res.put("hit", true);
                res.put("openedCount", opened);
                res.put("roundEnded", "round_end".equals(phase));
            } else {
                player.lettersMissed += 1;
                payToTabela(player, rules.wrongLetterPenalty);
                Player nextP = advanceTurn();
                touch(player.name + " \"" + letter + "\" dedi — kelimede yok! (-" + rules.wrongLetterPenalty + "p). Sıra: " + (nextP != null ? nextP.name : "-"), "letter_miss");
                res.put("ok", true);
                res.put("hit", false);
                res.put("openedCount", 0);
                res.put("roundEnded", false);
            }
        } catch (Exception ignored) { }
        return res;
    }

    public synchronized JSONObject guessWord(String playerId, String rawGuess) {
        JSONObject res = new JSONObject();
        try {
            if (!"playing".equals(phase) || roundState == null) {
                res.put("ok", false);
                res.put("error", "Aktif bir kelime turu yok.");
                return res;
            }
            RoundState rs = roundState;
            if (!rs.currentTurnPlayerId.equals(playerId)) {
                res.put("ok", false);
                res.put("error", "Şu an sıra sizde değil.");
                return res;
            }
            Player player = findPlayer(playerId);
            if (player == null) {
                res.put("ok", false);
                res.put("error", "Oyuncu bulunamadı.");
                return res;
            }
            Integer usedObj = rs.wrongGuessesThisWord.get(playerId);
            int used = usedObj == null ? 0 : usedObj;
            if (used >= rules.maxWrongGuessesPerWord) {
                res.put("ok", false);
                res.put("error", "Bu kelimede en fazla " + rules.maxWrongGuessesPerWord + " yanlış tahmin hakkınız var.");
                return res;
            }
            String guess = trUpper(rawGuess);
            if (guess.isEmpty()) {
                res.put("ok", false);
                res.put("error", "Tahmin alanı boş bırakılamaz.");
                return res;
            }

            rs.consecutivePasses = 0;
            if (guess.equals(currentWord.word)) {
                int won = tabela; // Tabela'daki tüm birikim son doğru tahmini yapana gider
                player.score += won;
                tabela = 0;
                player.wordsSolved += 1;
                endRound("solved", player, won, "TEBRİKLER! " + player.name + " \"" + currentWord.word + "\" kelimesini bildi ve Tabela'daki +" + won + " puanı aldı!");
                res.put("ok", true);
                res.put("correct", true);
                res.put("pointsWon", won);
            } else {
                player.wrongGuesses += 1;
                rs.wrongGuessesThisWord.put(playerId, used + 1);
                payToTabela(player, rules.wrongGuessPenalty);
                if (!checkAllExhaustedWhenLastLetter()) {
                    Player nextP = advanceTurn();
                    touch(player.name + " \"" + guess + "\" tahmin etti — YANLIŞ (-" + rules.wrongGuessPenalty + "p)! Sıra: " + (nextP != null ? nextP.name : "-"), "guess_miss");
                }
                res.put("ok", true);
                res.put("correct", false);
                res.put("penalty", rules.wrongGuessPenalty);
            }
        } catch (Exception ignored) { }
        return res;
    }

    public synchronized JSONObject passTurn(String playerId, boolean forceByHost, boolean timeout) {
        JSONObject res = new JSONObject();
        try {
            if (!"playing".equals(phase) || roundState == null) {
                res.put("ok", false);
                res.put("error", "Aktif bir kelime turu yok.");
                return res;
            }
            RoundState rs = roundState;
            if (!forceByHost && !rs.currentTurnPlayerId.equals(playerId)) {
                res.put("ok", false);
                res.put("error", "Şu an sıra sizde değil.");
                return res;
            }
            Player cur = findPlayer(rs.currentTurnPlayerId);
            List<Player> order = getTurnOrderPlayers();
            rs.consecutivePasses += 1;
            if (rs.consecutivePasses >= order.size()) {
                endRound("all_passed", null, 0, "Tüm oyuncular pas geçti. Cevap: " + currentWord.word + " (Puan verilmedi)");
                res.put("ok", true);
                res.put("roundEnded", true);
                return res;
            }
            Player nextP = advanceTurn();
            String reason = timeout ? "süresi doldu" : (forceByHost ? "sırası geçildi" : "pas geçti");
            touch((cur != null ? cur.name : "Oyuncu") + " " + reason + ". Sıra: " + (nextP != null ? nextP.name : "-"), "pass");
            res.put("ok", true);
            res.put("roundEnded", false);
        } catch (Exception ignored) { }
        return res;
    }

    public synchronized boolean checkTurnTimeout(long nowMs) {
        if (!"playing".equals(phase) || roundState == null) return false;
        if (roundState.turnDeadlineAt <= 0L) return false;
        if (nowMs >= roundState.turnDeadlineAt) {
            passTurn(roundState.currentTurnPlayerId, false, true);
            return true;
        }
        return false;
    }

    private JSONObject finishMatchNow() {
        JSONObject res = new JSONObject();
        try {
            List<Player> sorted = new ArrayList<>(players);
            Collections.sort(sorted, (a, b) -> Integer.compare(b.score, a.score));
            if (sorted.isEmpty()) {
                phase = "finished";
                res.put("ok", true);
                res.put("finished", true);
                return res;
            }
            int topScore = sorted.get(0).score;
            List<Player> leaders = new ArrayList<>();
            for (Player p : sorted) if (p.score == topScore) leaders.add(p);

            int remainingTabela = tabela;
            winners.clear();
            if (leaders.size() == 1) {
                Player champ = leaders.get(0);
                champ.tabelaBonus = remainingTabela;
                champ.score += remainingTabela;
                tabelaAwarded = remainingTabela;
                tabela = 0;
                winners.add(champ.id);
                phase = "finished";
                touch("MAÇ BİTTİ! Şampiyon " + champ.name + (remainingTabela > 0 ? " (Tabela'da kalan " + remainingTabela + " puanı da aldı)" : "") + "!", "match_end");
            } else {
                int each = remainingTabela / leaders.size();
                int rem = remainingTabela % leaders.size();
                for (int i = 0; i < leaders.size(); i++) {
                    Player p = leaders.get(i);
                    int bonus = each + (i == 0 ? rem : 0);
                    p.tabelaBonus = bonus;
                    p.score += bonus;
                    winners.add(p.id);
                }
                tabelaAwarded = remainingTabela;
                tabela = 0;
                phase = "finished";
                touch("MAÇ BERABERE BİTTİ!" + (remainingTabela > 0 ? " Tabela'da kalan " + remainingTabela + "p liderler arasında paylaşıldı." : ""), "match_end");
            }
            res.put("ok", true);
            res.put("finished", true);
        } catch (Exception ignored) { }
        return res;
    }

    public synchronized JSONObject proceedFromRoundEnd() {
        JSONObject res = new JSONObject();
        try {
            if (!"round_end".equals(phase)) {
                res.put("ok", false);
                res.put("error", "Tur sonu durumunda değil.");
                return res;
            }
            if (roundNumber < totalRounds && !deck.isEmpty()) {
                return beginNextWord();
            }
            List<Player> sorted = new ArrayList<>(players);
            Collections.sort(sorted, (a, b) -> Integer.compare(b.score, a.score));
            if (sorted.size() > 1) {
                int topScore = sorted.get(0).score;
                List<Player> leaders = new ArrayList<>();
                for (Player p : sorted) if (p.score == topScore) leaders.add(p);
                if (leaders.size() > 1 && tieBreakerCount < 2 && !deck.isEmpty()) {
                    isTieBreaker = true;
                    tieBreakerCount += 1;
                    eligibleTurnPlayerIds = new ArrayList<>();
                    StringBuilder names = new StringBuilder();
                    for (int i = 0; i < leaders.size(); i++) {
                        eligibleTurnPlayerIds.add(leaders.get(i).id);
                        if (i > 0) names.append(" ve ");
                        names.append(leaders.get(i).name);
                    }
                    touch("BERABERLİK! " + names + " arasında ALTIN KELİME uzatması başlıyor!", "tie_breaker");
                    return beginNextWord();
                }
            }
            return finishMatchNow();
        } catch (Exception ignored) { }
        return res;
    }

    public synchronized JSONObject resetToLobby() {
        JSONObject res = new JSONObject();
        try {
            phase = "lobby";
            currentWord = null;
            roundState = null;
            roundHistory.clear();
            winners.clear();
            tabelaAwarded = 0;
            isTieBreaker = false;
            tieBreakerCount = 0;
            eligibleTurnPlayerIds = null;
            tabela = 0;
            initialTabela = 0;
            for (Player p : players) {
                p.score = rules.startingScore;
                p.wordsSolved = 0;
                p.lettersHit = 0;
                p.lettersMissed = 0;
                p.wrongGuesses = 0;
                p.tabelaBonus = 0;
            }
            touch("Oda yeni maç için lobiye döndü.", "lobby");
            res.put("ok", true);
        } catch (Exception ignored) { }
        return res;
    }

    public synchronized JSONObject getPublicState(String viewerId, String joinUrl, boolean canServeApk) {
        JSONObject st = new JSONObject();
        try {
            st.put("roomId", roomId);
            st.put("roomName", roomName);
            st.put("hostId", hostId);
            st.put("viewerId", viewerId != null ? viewerId : JSONObject.NULL);
            st.put("phase", phase);
            st.put("version", version);
            st.put("serverNowMs", System.currentTimeMillis());
            st.put("joinUrl", joinUrl != null ? joinUrl : "");
            st.put("canServeApk", canServeApk);

            JSONObject ro = new JSONObject();
            ro.put("startingScore", rules.startingScore);
            ro.put("letterValue", rules.letterValue);
            ro.put("correctLetterCost", rules.correctLetterCost);
            ro.put("wrongLetterPenalty", rules.wrongLetterPenalty);
            ro.put("wrongGuessPenalty", rules.wrongGuessPenalty);
            ro.put("wordCount", rules.wordCount);
            ro.put("maxWrongGuessesPerWord", rules.maxWrongGuessesPerWord);
            ro.put("turnSeconds", rules.turnSeconds);
            ro.put("allowNegativeScore", rules.allowNegativeScore);
            st.put("rules", ro);

            st.put("tabela", tabela);
            st.put("initialTabela", initialTabela);
            st.put("tabelaAwarded", tabelaAwarded);
            st.put("roundNumber", roundNumber);
            st.put("totalRounds", totalRounds);
            st.put("isTieBreaker", isTieBreaker);

            if (eligibleTurnPlayerIds != null) {
                JSONArray eArr = new JSONArray();
                for (String id : eligibleTurnPlayerIds) eArr.put(id);
                st.put("eligibleTurnPlayerIds", eArr);
            } else {
                st.put("eligibleTurnPlayerIds", JSONObject.NULL);
            }

            st.put("wordBankCount", wordBank.size());
            JSONArray selArr = new JSONArray();
            for (String c : selectedCategories) selArr.put(c);
            st.put("selectedCategories", selArr);

            Map<String, Integer> catCounts = new HashMap<>();
            for (WordEntry w : wordBank) {
                Integer cur = catCounts.get(w.hint);
                catCounts.put(w.hint, (cur == null ? 0 : cur) + 1);
            }
            JSONObject catObj = new JSONObject();
            for (Map.Entry<String, Integer> e : catCounts.entrySet()) {
                catObj.put(e.getKey(), e.getValue());
            }
            st.put("categoryCounts", catObj);

            JSONArray pArr = new JSONArray();
            for (Player p : players) {
                JSONObject po = new JSONObject();
                po.put("id", p.id);
                po.put("name", p.name);
                po.put("isHost", p.isHost);
                po.put("isBot", p.isBot);
                po.put("score", p.score);
                po.put("wordsSolved", p.wordsSolved);
                po.put("lettersHit", p.lettersHit);
                po.put("lettersMissed", p.lettersMissed);
                po.put("wrongGuesses", p.wrongGuesses);
                po.put("tabelaBonus", p.tabelaBonus);
                po.put("connected", p.connected);
                pArr.put(po);
            }
            st.put("players", pArr);

            boolean revealSecret = "round_end".equals(phase) || "finished".equals(phase);
            if (roundState != null) {
                RoundState rs = roundState;
                JSONObject rObj = new JSONObject();
                rObj.put("hint", rs.hint);
                JSONArray mArr = new JSONArray();
                for (int i = 0; i < rs.chars.length; i++) {
                    boolean isSp = " ".equals(rs.chars[i]);
                    JSONObject mo = new JSONObject();
                    mo.put("isSpace", isSp);
                    mo.put("ch", (isSp || rs.revealed[i] || revealSecret) ? rs.chars[i] : JSONObject.NULL);
                    mArr.put(mo);
                }
                rObj.put("maskedLetters", mArr);
                rObj.put("totalLetters", rs.totalLetters);
                rObj.put("unrevealedCount", rs.unrevealedCount);
                rObj.put("startingPoints", rs.startingPoints);
                rObj.put("currentPoints", rs.currentPoints);
                rObj.put("canPickLetter", rs.unrevealedCount > 1);

                JSONArray tArr = new JSONArray();
                for (TriedLetter tl : rs.triedLetters) {
                    JSONObject to = new JSONObject();
                    to.put("letter", tl.letter);
                    to.put("hit", tl.hit);
                    to.put("byId", tl.byId);
                    to.put("byName", tl.byName);
                    to.put("openedCount", tl.openedCount);
                    tArr.put(to);
                }
                rObj.put("triedLetters", tArr);

                JSONObject wgObj = new JSONObject();
                for (Map.Entry<String, Integer> e : rs.wrongGuessesThisWord.entrySet()) {
                    wgObj.put(e.getKey(), e.getValue());
                }
                rObj.put("wrongGuessesThisWord", wgObj);
                rObj.put("consecutivePasses", rs.consecutivePasses);
                rObj.put("currentTurnPlayerId", rs.currentTurnPlayerId);
                rObj.put("turnStartedAt", rs.turnStartedAt);
                rObj.put("turnDeadlineAt", rs.turnDeadlineAt);
                rObj.put("outcome", rs.outcome != null ? rs.outcome : JSONObject.NULL);
                rObj.put("winnerId", rs.winnerId != null ? rs.winnerId : JSONObject.NULL);
                rObj.put("winnerName", rs.winnerName != null ? rs.winnerName : JSONObject.NULL);
                rObj.put("pointsWon", rs.pointsWon);
                rObj.put("revealedWord", revealSecret && currentWord != null ? currentWord.word : JSONObject.NULL);
                st.put("round", rObj);
            } else {
                st.put("round", JSONObject.NULL);
            }

            JSONArray hArr = new JSONArray();
            for (RoundHistoryItem hi : roundHistory) {
                JSONObject ho = new JSONObject();
                ho.put("roundNumber", hi.roundNumber);
                ho.put("isTieBreaker", hi.isTieBreaker);
                ho.put("hint", hi.hint);
                ho.put("word", hi.word);
                ho.put("startingPoints", hi.startingPoints);
                ho.put("outcome", hi.outcome);
                ho.put("winnerId", hi.winnerId != null ? hi.winnerId : JSONObject.NULL);
                ho.put("winnerName", hi.winnerName != null ? hi.winnerName : JSONObject.NULL);
                ho.put("pointsWon", hi.pointsWon);
                ho.put("tabelaAfter", hi.tabelaAfter);
                hArr.put(ho);
            }
            st.put("roundHistory", hArr);

            JSONArray evArr = new JSONArray();
            int evLim = Math.min(12, events.size());
            for (int i = 0; i < evLim; i++) {
                GameEvent ge = events.get(i);
                JSONObject eo = new JSONObject();
                eo.put("id", ge.id);
                eo.put("ts", ge.ts);
                eo.put("type", ge.type);
                eo.put("text", ge.text);
                evArr.put(eo);
            }
            st.put("events", evArr);

            JSONArray wArr = new JSONArray();
            for (String wid : winners) wArr.put(wid);
            st.put("winners", wArr);
        } catch (Exception ignored) { }
        return st;
    }
}
