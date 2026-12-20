package com.example.backend.ai;

import com.example.backend.ai.vo.AiFollowUp;
import com.example.backend.common.BizException;
import com.example.backend.enums.StrengthPreference;
import com.example.backend.enums.TeaCategory;
import tools.jackson.databind.ObjectMapper;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.Instant;
import java.util.*;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import static com.example.backend.ai.TeaQuestionClassifier.*;

final class RecommendationSession {
    static final Set<String> KEYS = Set.of("category","strength","favorite","count","include","exclude",
            "clearName","clearExclusions","soft","removeSoft","clearSoft","similar","clearSimilar","repeat","noRepeat");
    static final int INVALID_STATE = 40071;
    static final int STATE_LIMIT = 40072;
    private static final Pattern OTHER_CHOICES = Pattern.compile(
            "(?:还有其他的吗|还有别的吗|换一款|再推荐一款|还有其他选择吗"
                    + "|按照刚才的需求[，,]还有其他(?:选择吗|茶叶可以推荐吗)"
                    + "|除了([^，,。！？!?\\r\\n]{1,64})[，,]还有其他符合刚才需求的茶吗)[？?]?");
    record Change(Result base, Map<String,String> delta, String question) {}

    static boolean asking(String raw) {
        String q = raw.strip();
        return q.contains("?") || q.contains("？") || q.matches(".*(?:是否|能否|可否|能不能|可不可以|是不是|要不要).*")
                || q.matches(".*[吗么呢嘛][。！!]*");
    }

    // 只有明确说明重新开始，才允许整组重置。模型的 NEW 标签不能单独清空已有条件。
    static boolean reset(String raw) {
        return !asking(raw) && raw.strip().matches("^(?:重新开始|重新推荐|重新选茶|清空(?:所有)?(?:推荐)?条件|换个新需求|从头推荐)(?:[，,。！!：: ].*|$)");
    }

    private static void addSoft(Set<String> target, String value) {
        for (var part : value.split("[，,、；;]|并且|而且|同时|以及")) {
            var text = part.strip();
            if (!text.isBlank()) target.add(text);
        }
    }

    private static void removeSoft(Set<String> target, String old) {
        String requested = old.strip();
        target.removeIf(text -> text.equals(requested)
                || text.replaceFirst("^(?:想要|带有|喜欢|偏好|要|带)", "").strip().equals(requested));
    }
    record Filter(String category, String strength, FavoriteMode favorite, boolean similar, boolean repeat,
                  String name, List<String> omitted, List<String> soft, int count) {
        static Filter empty() { return new Filter(null,null,FavoriteMode.NONE,false,false,null,List.of(),List.of(),1); }
        String mode() { return (similar ? "SIMILAR_" : "") + favorite.name(); }

        Filter withoutName() {
            if (name == null) return this;
            return new Filter(category, strength, favorite, similar, repeat, null, omitted, soft, count);
        }

        Filter merge(Change change) {
            var d = change.delta();
            var b = change.base();
            var names = new LinkedHashSet<>(omitted);
            if (d.containsKey("clearExclusions")) names.clear();
            String chosen = d.containsKey("clearName") ? null : name;
            if (d.containsKey("include")) {
                chosen = b.teaName();
                names.remove(chosen);
            } else if (d.containsKey("exclude")) {
                names.add(b.teaName());
                if (Objects.equals(chosen,b.teaName())) chosen = null;
            }
            var other = new LinkedHashSet<String>();
            for (var existing : soft) addSoft(other,existing);
            if (d.containsKey("clearSoft")) other.clear();
            if (d.containsKey("removeSoft")) removeSoft(other,d.get("removeSoft"));
            if (d.containsKey("soft")) addSoft(other,d.get("soft"));
            boolean like = b.favoriteMode()==FavoriteMode.SIMILAR_NEW || d.containsKey("similar");
            FavoriteMode fav = favorite;
            if (d.containsKey("favorite") && b.favoriteMode()!=FavoriteMode.SIMILAR_NEW) fav=b.favoriteMode();
            boolean allow=d.containsKey("repeat") && !asking(change.question());
            return new Filter(d.containsKey("category") ? b.requiredCategory() : category,
                    d.containsKey("strength") ? b.requiredStrength() : strength, fav,
                    !d.containsKey("clearSimilar") && (similar || like),
                    !d.containsKey("noRepeat") && (allow || repeat), chosen, List.copyOf(names),
                    List.copyOf(other), d.containsKey("count") ? b.recommendCount() : count);
        }

        Filter adjust(Option o) {
            return new Filter(o.key.equals("category") ? o.value : category,
                    o.key.equals("strength") ? o.value : strength,
                    o.key.equals("favorite") ? FavoriteMode.NONE : favorite, similar,
                    o.key.equals("repeat") || repeat, name, omitted, soft, count);
        }

        List<Option> diagnose(boolean seen, Predicate<Filter> exists) {
            List<Option> options = new ArrayList<>();
            if (favorite!=FavoriteMode.NONE) {
                var o = new Option("favorite",null,favorite==FavoriteMode.ONLY_CURRENT ?
                        "允许推荐未收藏茶叶" : "允许推荐已收藏茶叶");
                if (exists.test(adjust(o))) options.add(o);
            }
            if (strength!=null) {
                for (var s : List.of(StrengthPreference.MEDIUM,StrengthPreference.LIGHT,StrengthPreference.STRONG)) {
                    if (strength.equals(s.getLabel())) continue;
                    var o = new Option("strength",s.getLabel(),"改为"+s.getLabel()+"口味");
                    if (exists.test(adjust(o))) { options.add(o); break; }
                }
            }
            if (category!=null) {
                // 确认时重用已验证的具体茶类，避免再次选中原茶类。
                for (var type : TeaCategory.values()) {
                    if (category.equals(type.label)) continue;
                    var o = new Option("category",type.label,"尝试其他茶类（"+type.label+"）");
                    if (exists.test(adjust(o))) { options.add(o); break; }
                }
            }
            if (seen && !repeat) {
                var o = new Option("repeat",null,"允许重复推荐");
                if (exists.test(adjust(o))) options.add(o);
            }
            return List.copyOf(options);
        }
    }
    record Option(String key,String value,String label,List<Long> rejected) {
        Option(String key,String value,String label) { this(key,value,label,List.of()); }
        Option { rejected=rejected==null?List.of():List.copyOf(rejected); }
        AiFollowUp button() { return new AiFollowUp(label,"调整推荐："+label); }
    }
    record State(long owner,long until,Filter filter,List<Long> seen,List<Option> options) {
        static State start(long uid,List<Long> previous) {
            return new State(uid,Instant.now().getEpochSecond()+86400,null,previous,List.of());
        }
        State update(Filter f,List<Long> selected,List<Option> pending) {
            var ids = new LinkedHashSet<>(seen);
            ids.addAll(selected);
            return new State(owner,until,f,List.copyOf(ids),pending);
        }
        State withoutOptions() { return options.isEmpty() ? this : update(filter,List.of(),List.of()); }

        Plan direct(String raw) {
            String q = raw.strip().replaceAll("[。！!]+$","");
            var otherChoices = OTHER_CHOICES.matcher(q);
            if (filter != null && otherChoices.matches()) {
                var next = plan(filter.withoutName(), RecommendationAction.ALTERNATIVE);
                return new Plan(next.state(), next.result(), false, next.rejected(), otherChoices.group(1));
            }
            if (asking(raw)) {
                if (filter!=null && (q.matches(".*(?:重复推荐|允许推荐|调整推荐：).*|(?:可以|好|好的|行|同意|确认|可以的|好啊)(?:吗|么|呢|嘛)?[?？。！!]*")
                        || options.stream().anyMatch(o -> q.contains(o.label()))))
                    return new Plan(this,null,true);
                return null;
            }
            if (filter!=null) {
                if (q.matches("(?:不允许|禁止|不要|不可以)重复推荐"))
                    return plan(new Filter(filter.category,filter.strength,filter.favorite,filter.similar,false,
                            filter.name,filter.omitted,filter.soft,filter.count),RecommendationAction.REFINE);
            }
            if (filter==null) return q.startsWith("调整推荐：") ? new Plan(this,null,true) : null;
            boolean yes = q.matches("可以|好|好的|行|同意|可以的|好啊|确认");
            if (yes && options.size()!=1) return new Plan(this,null,true);
            for (Option o:options) {
                if (yes || q.equals(o.label) || q.equals(o.button().question())
                        || (o.key.equals("category") && q.equals("尝试其他茶类"))) {
                    var chosen=plan(filter.adjust(o),RecommendationAction.REFINE);
                    return new Plan(chosen.state,chosen.result,false,o.rejected);
                }
            }
            if (q.startsWith("调整推荐：")) return new Plan(this,null,true);
            for (var s:StrengthPreference.values()) {
                if (q.matches("(?:口味|浓淡)?(?:改成|改为|换成|换为|调到|调成)?"+s.getLabel()+"(?:口味|一点)?"))
                    return plan(filter.adjust(new Option("strength",s.getLabel(),"")),RecommendationAction.REFINE);
            }
            if (q.equals("允许重复推荐")) return plan(filter.adjust(new Option("repeat",null,"")),RecommendationAction.REFINE);
            return null;
        }
        Plan resolve(Change c) {
            Result b=c.base();
            if (b.intent()!=Intent.RECOMMEND) return new Plan(withoutOptions(),b,false);
            var action=b.recommendationAction();
            if (filter==null && action!=RecommendationAction.NEW && !reset(c.question())) return new Plan(this,null,true);
            boolean fresh = filter==null || reset(c.question());
            if (fresh && filter!=null) action=RecommendationAction.NEW;
            if (!fresh && action==RecommendationAction.NEW) action=RecommendationAction.REFINE;
            if (!fresh && c.delta().isEmpty() && action!=RecommendationAction.ALTERNATIVE)
                return new Plan(this,null,true);
            Filter initial = fresh ? Filter.empty() : filter;
            if (fresh && b.favoriteMode()==FavoriteMode.SIMILAR_NEW)
                initial = new Filter(null,null,FavoriteMode.EXCLUDE_CURRENT,false,false,null,List.of(),List.of(),1);
            if (!fresh && !options.isEmpty() && c.delta().keySet().stream()
                    .filter(k->Set.of("category","strength","favorite","repeat").contains(k)).count()>1)
                return new Plan(this,null,true);
            if (action == RecommendationAction.ALTERNATIVE) initial = initial.withoutName();
            return plan(initial.merge(c),action);
        }
        Plan plan(Filter next, RecommendationAction action) {
            var mode = next.similar ? FavoriteMode.SIMILAR_NEW : next.favorite;
            var b = new Result(Scope.IN_SCOPE, Intent.RECOMMEND,next.name,
                    "按当前条件推荐，其他要求："+next.soft+(next.similar?"，须与我的收藏相似":""),
                    next.count,mode,action,next.category,next.strength);
            // 换茶仅本轮排除已推荐项，以后仍保留用户的重复偏好。
            var state = update(next, List.of(), List.of());
            return new Plan(state, b, false, action == RecommendationAction.ALTERNATIVE && next.repeat() ? seen : List.of());
        }
    }
    record Plan(State state, Result result, boolean clarify, List<Long> rejected, String excludedTeaName) {
        Plan(State state,Result result,boolean clarify) { this(state,result,clarify,List.of()); }
        Plan(State state, Result result, boolean clarify, List<Long> rejected) {
            this(state, result, clarify, rejected, null);
        }
        Result classification() {
            return clarify ? new Result(Scope.UNCLEAR,null,null,null) : result;
        }
    }
    private static byte[] sign(String secret,String payload) {
        try {
            var mac=Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8),"HmacSHA256"));
            return mac.doFinal(("ming-reco-v1:"+payload).getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) { throw new IllegalStateException(e); }
    }
    static String encode(ObjectMapper mapper,String secret,State state) {
        var enc=Base64.getUrlEncoder().withoutPadding();
        String body=enc.encodeToString(mapper.writeValueAsBytes(state));
        String token=body+"."+enc.encodeToString(sign(secret,body));
        if (token.length()>16384) throw new BizException(STATE_LIMIT,"推荐条件过多，请重新提出需求");
        return token;
    }
    static State read(ObjectMapper mapper,String secret,long uid,String token,List<Long> seen) {
        if (token==null || token.isEmpty()) return State.start(uid,seen);
        if (token.length()>16384) throw new BizException(STATE_LIMIT,"推荐会话超限");
        try {
            int dot=token.indexOf('.');
            String body=token.substring(0,dot);
            String expected=Base64.getUrlEncoder().withoutPadding().encodeToString(sign(secret,body));
            if (MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),token.substring(dot+1).getBytes(StandardCharsets.UTF_8))) {
                State s=mapper.readValue(Base64.getUrlDecoder().decode(body),State.class);
                if (s.owner==uid && s.until>Instant.now().getEpochSecond()) return s;
            }
        } catch (RuntimeException ignored) { /* 无效快照不给予任何放宽权限 */ }
        throw new BizException(INVALID_STATE,"推荐会话已失效，请重新提出需求");
    }
}


