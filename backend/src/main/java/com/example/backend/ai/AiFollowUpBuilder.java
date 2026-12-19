package com.example.backend.ai;

import com.example.backend.ai.vo.AiChatBrewCard;
import com.example.backend.ai.vo.AiChatTeaCard;
import com.example.backend.ai.vo.AiFollowUp;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.regex.Pattern;

/** 只读取本轮分类、已确认卡片和近期问题，不调用模型。 */
public final class AiFollowUpBuilder {
    private static final Pattern PUNCTUATION = Pattern.compile("[\\s\\p{Z}\\p{P}]+");
    private static final List<String> UTENSILS = List.of("紫砂壶", "盖碗", "玻璃杯");

    private AiFollowUpBuilder() {}

    // 将同一主题的常用问法和模板放在一起，避免依赖按钮文案做判断。
    private record Template(String label, String question, String topic) {
        boolean alreadyAsked(String query) {
            return Pattern.compile(topic).matcher(query).find();
        }
    }

    private static final Template TASTE = new Template("口感怎么样？", "%s的口感怎么样？", "口感|味道|喝起来|好喝");
    private static final Template COLD = new Template("适合冷泡吗？", "%s适合冷泡吗？", "冷泡|冷水泡");
    private static final Template SAVE = new Template("怎么保存？", "%s应该怎么保存？", "保存|储存|存放");
    private static final Template CLEAN = new Template("怎么清洗？", "%s应该怎么清洗？", "清洗|清洁|茶垢");
    private static final Template CHOOSE = new Template("怎么挑选？", "新手应该怎么挑选%s？", "挑选|怎么选");
    private static final Template PAIR = new Template("适合泡什么茶？", "%s适合泡什么茶？", "泡什么茶|泡哪种茶");
    private static final String OTHER = "其他选择|还有别的|换一款|其他符合|还有其他";

    private static final List<Template> BREW = List.of(
            new Template("可以泡几次？", "%s可以泡几次？", "泡几次|泡几遍|几泡|耐泡"),
            new Template("为什么会苦？", "%s为什么泡出来会苦？", "苦|涩"),
            COLD,
            new Template("需要洗茶吗？", "%s冲泡前需要洗茶吗？", "洗茶"),
            new Template("放多少茶叶？", "%s一次应该放多少茶叶？", "投茶量|多少克|放多少"));
    private static final List<Template> INFO = List.of(
            TASTE,
            new Template("怎么冲泡？", "%s怎么泡？", "怎么泡|怎么冲泡|泡法|如何冲泡"),
            new Template("产地在哪里？", "%s的主要产地在哪里？", "产地|哪里产|产自"),
            SAVE,
            new Template("有什么特点？", "%s有什么特点？", "特点|特征"));
    private static final List<Template> SINGLE = List.of(
            COLD, new Template("还有其他选择吗？", "除了%s，还有其他符合刚才需求的茶吗？", OTHER), TASTE, SAVE);
    private static final List<Template> MULTIPLE = List.of(
            new Template("哪款更清淡？", "刚才推荐的茶中，哪款口感更清淡？", "更清淡"),
            new Template("有什么区别？", "刚才推荐的几款茶有什么区别？", "区别|差异|对比"),
            new Template("还有其他选择吗？", "按照刚才的需求，还有其他茶叶可以推荐吗？", OTHER));
    private static final List<Template> STORAGE = List.of(
            new Template("可以保存多久？", "%s可以保存多久？", "保存多久|放多久|保质期"),
            new Template("需要冷藏吗？", "%s需要放冰箱冷藏吗？", "冷藏|冰箱"),
            new Template("怎么防潮？", "%s应该怎么防潮？", "防潮|受潮"),
            new Template("怎么判断变质？", "怎么判断%s是否已经变质？", "变质"));

    // 不依赖任何候选 ID 或茶名，不把用户的筛选条件当成已推荐的茶。
    private static final List<Template> RECOMMEND_OPTIONS = List.of(
            new Template("还有其他选择吗？", "按照刚才的需求，还有其他选择吗？", OTHER),
            new Template("有哪些茶可以推荐？", "如果放宽茶类限制，茶库里有哪些茶可以推荐？", "有哪些茶可以推荐|放宽茶类"),
            new Template("怎么按口味选茶？", "怎么根据喜欢的口味挑选茶叶？", "按口味|根据喜欢的口味"));
    private static final List<Template> BREW_OPTIONS = List.of(
            new Template("水温怎么控制？", "泡茶时水温怎么控制？", "水温|几度|多少度"),
            new Template("投茶量多少合适？", "泡茶时投茶量多少合适？", "投茶量|多少克|放多少"),
            new Template("浸泡时间怎么调整？", "怎么根据茶汤浓淡调整浸泡时间？", "泡多久|时间|几秒|几分钟"),
            new Template("怎么避免苦涩？", "泡茶时怎么避免苦涩？", "苦|涩"));
    private static final List<Template> COMPARE_BREW = List.of(
            new Template("冲泡方法有什么区别？", "刚才提到的几款茶，冲泡方法有什么区别？", "区别|差异|对比"),
            new Template("哪款更耐泡？", "刚才提到的几款茶，哪款更耐泡？", "耐泡|泡几次|几泡"),
            new Template("水温要分开控制吗？", "刚才提到的几款茶需要分别用多少度的水冲泡？", "水温|几度|多少度"));
    private static final List<Template> INFO_OPTIONS = List.of(
            new Template("不同茶类有什么区别？", "不同茶类的工艺和口感有什么区别？", "区别|差异|对比"),
            new Template("新手适合喝什么茶？", "刚开始喝茶的人适合喝什么茶？", "新手|刚开始喝茶"),
            new Template("怎么辨别茶叶品质？", "挑茶时怎么辨别茶叶品质？", "品质|好坏"));
    private static final List<Template> TEAWARE_OPTIONS = List.of(
            new Template("不同茶具怎么保养？", "不同材质的茶具应该怎么保养？", "保养"),
            new Template("茶具怎么搭配茶叶？", "不同茶类适合搭配哪些茶具？", "搭配|适合泡"),
            new Template("新手需要哪些茶具？", "新手泡茶需要哪些基本茶具？", "新手|基本茶具"));
    private static final List<Template> GENERAL_OPTIONS = List.of(
            new Template("新手怎么选茶？", "新手怎么选茶？", "新手|选茶"),
            new Template("泡茶有哪些讲究？", "日常泡茶有哪些讲究？", "泡茶|冲泡"),
            new Template("品茶要注意什么？", "品茶时要注意什么？", "品茶"));

    private static final Pattern MULTI_TEA = Pattern.compile(
            "几款茶|两款茶|这两种茶|哪款更|(?:[\\p{IsHan}]{2,10})(?:和|与|、|跟|以及)[\\p{IsHan}]{2,10}(?:怎么泡|如何泡|怎么冲泡|如何冲泡|的泡法|分别|哪个|哪款)");

    public static List<AiFollowUp> build(TeaQuestionClassifier.Result result, String currentQuestion,
            List<TeaQuestionClassifier.Turn> history, AiChatBrewCard brewCard, List<AiChatTeaCard> cards) {
        if (result == null || result.scope() != TeaQuestionClassifier.Scope.IN_SCOPE || result.intent() == null) {
            return List.of();
        }
        String query = normalize(result.query()) + " " + normalize(currentQuestion);
        String target = brewCard == null ? result.teaName() : brewCard.teaName();
        target = validTarget(target);
        List<Template> templates = List.of();
        List<Template> category = List.of();
        switch (result.intent()) {
            case BREW_GUIDE -> {
                String question = result.query() == null ? currentQuestion : result.query();
                if (target != null) templates = BREW;
                else if (question != null && MULTI_TEA.matcher(question).find()) templates = COMPARE_BREW;
                category = BREW_OPTIONS;
            }
            case TEA_INFO -> {
                if (target != null) templates = INFO;
                category = INFO_OPTIONS;
            }
            case RECOMMEND -> {
                category = RECOMMEND_OPTIONS;
                if (cards != null && cards.size() == 1) {
                    target = validTarget(cards.get(0).name());
                    templates = SINGLE;
                } else if (cards != null && cards.size() > 1) {
                    templates = MULTIPLE;
                }
            }
            case TEAWARE -> {
                var matches = UTENSILS.stream().filter(query::contains).toList();
                category = TEAWARE_OPTIONS;
                if (matches.size() != 1) break;
                target = matches.get(0);
                templates = switch (target) {
                    case "紫砂壶" -> List.of(
                            new Template("怎么保养？", "%s应该怎么保养？", "保养"),
                            new Template("需要开壶吗？", "新买的%s需要开壶吗？", "开壶"), PAIR, CLEAN);
                    case "盖碗" -> List.of(
                            new Template("怎么拿不烫手？", "%s怎么拿才不烫手？", "烫手|怎么拿"), CHOOSE, PAIR, CLEAN);
                    default -> List.of(PAIR, CLEAN, CHOOSE);
                };
            }
            case GENERAL -> {
                if (query.matches(".*(保存|储存|存放|冷藏|保质期|受潮|防潮|变质).*")) {
                    if (target == null) target = "茶叶";
                    templates = STORAGE;
                }
            }
            default -> { return List.of(); }
        }
        if (target == null) target = "";
        var asked = new HashSet<String>();
        asked.add(normalize(currentQuestion));
        asked.add(normalize(result.query()));
        if (history != null) {
            for (var turn : history) {
                if (turn != null && turn.role() == TeaQuestionClassifier.Role.user) {
                    asked.add(normalize(turn.content()));
                }
            }
        }
        var items = new ArrayList<AiFollowUp>();
        // 优先保留具体追问。已有两项时无需用通用问题凑数。
        for (var level : List.of(templates, category, GENERAL_OPTIONS)) {
            for (var template : level) {
                if (target.isEmpty() && template.question().contains("%s")) continue;
                String label = template.label();
                String question = template.question().formatted(target);
                if (template.alreadyAsked(query) || asked.contains(normalize(label))
                        || !asked.add(normalize(question))) continue;
                asked.add(normalize(label));
                items.add(new AiFollowUp(label, question));
                if (items.size() == 3) break;
            }
            if (items.size() >= 2) break;
        }
        return List.copyOf(items);
    }

    private static String validTarget(String target) {
        if (target == null || target.isBlank() || target.length() > 64
                || target.codePoints().anyMatch(Character::isISOControl)) return null;
        return target.strip();
    }

    private static String normalize(String text) {
        return text == null ? "" : PUNCTUATION.matcher(text).replaceAll("");
    }
}
