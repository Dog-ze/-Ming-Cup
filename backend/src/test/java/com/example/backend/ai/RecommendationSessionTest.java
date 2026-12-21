package com.example.backend.ai;

import org.junit.jupiter.api.Test;
import java.util.*;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;
import static com.example.backend.ai.RecommendationSession.*;
import static com.example.backend.ai.TeaQuestionClassifier.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class RecommendationSessionTest {
    private final Filter original=new Filter("红茶","清淡",FavoriteMode.EXCLUDE_EVER,true,false,
            "正山小种",List.of("金骏眉"),List.of("花香"),2);
    private final State state=State.start(9,List.of(1L)).update(original,List.of(2L),List.of());

    @Test void multipleTurnsKeepOtherRequirements() {
        var next=state.direct("改成适中").state().direct("还有其他的吗").state();
        assertEquals(new Filter("红茶","适中",FavoriteMode.EXCLUDE_EVER,true,false,null,
                List.of("金骏眉"),List.of("花香"),2),next.filter());
        assertEquals(List.of(1L,2L),next.seen());
        assertEquals("SIMILAR_EXCLUDE_EVER",next.filter().mode());
    }

    @Test void otherChoicePromptsUseTheExistingFilter() {
        for (String question : List.of("还有其他选择吗？", "按照刚才的需求，还有其他选择吗？",
                "按照刚才的需求，还有其他茶叶可以推荐吗？", "除了金骏眉，还有其他符合刚才需求的茶吗？")) {
            var plan = state.direct(question);
            assertEquals(RecommendationAction.ALTERNATIVE, plan.result().recommendationAction());
            assertEquals(new Filter("红茶", "清淡", FavoriteMode.EXCLUDE_EVER, true, false,
                    null, original.omitted(), original.soft(), 2), plan.state().filter());
            assertEquals(state.seen(), plan.state().seen());
            assertNull(State.start(9, List.of()).direct(question));
        }
        assertNull(state.direct("除了金骏眉，还有其他符合刚才需求的茶吗？改成绿茶"));
    }

    @Test void excludesBothKindsOfHistoryAcrossCommonPhrasings() {
        var start = State.start(9L, List.of());
        for (String question : List.of("有没有我没收藏或记录过的？", "还有没有我未记录或收藏过的茶叶？",
                "请给我推荐一些我没收藏过也没记录过的茶叶")) {
            var plan = start.direct(question);
            assertNotNull(plan, question);
            assertEquals(FavoriteMode.EXCLUDE_EVER, plan.state().filter().favorite(), question);
            assertTrue(plan.state().filter().untried(), question);
        }
        assertNull(start.direct("推荐一些我没收藏或记录过的茶，预算100元"));
        assertNull(start.direct("有没有我收藏或记录过的茶？"));
    }
    @Test void alternativeReleasesOnlyThePreviousNameAndAcceptsNewExplicitName() {
        var base = new Result(Scope.IN_SCOPE, Intent.RECOMMEND, "祁门红茶", "换成祁门红茶", 1,
                FavoriteMode.NONE, RecommendationAction.ALTERNATIVE, null, null);
        var next = state.resolve(new Change(base, Map.of("include", "祁门红茶"), "换成祁门红茶"));
        assertEquals("祁门红茶", next.state().filter().name());
        assertEquals(original.omitted(), next.state().filter().omitted());
        assertEquals(original.name(), state.direct("改成适中").state().filter().name());
    }

    @Test void probesAreIndependentAndConsentMustBeSpecific() {
        assertTrue(original.diagnose(true,f->false).isEmpty());
        var options=original.diagnose(true,f->true);
        assertEquals(4,options.size());
        var pending=state.update(original,List.of(),options);
        assertTrue(pending.direct("可以").clarify());
        assertTrue(pending.direct("调整推荐：允许重复推荐").state().filter().repeat());
        var allowed=pending.direct("允许推荐已收藏茶叶").state().filter();
        assertEquals("SIMILAR_NONE",allowed.mode());
        assertFalse(allowed.repeat());
        assertEquals("正山小种",allowed.name());
        var only=original.diagnose(true,f->"适中".equals(f.strength()) && !f.repeat()
                && f.favorite()==FavoriteMode.EXCLUDE_EVER && "红茶".equals(f.category()));
        assertEquals(1,only.size());
        assertEquals("适中",state.update(original,List.of(),only).direct("可以").state().filter().strength());
    }
    @Test void questionsNeverGrantConsent() {
        var pending=state.update(original,List.of(),List.of(new Option("repeat",null,"允许重复推荐")));
        for (String q : List.of("允许重复推荐？","可以?","允许重复推荐吗","可以吗？","调整推荐：允许重复推荐？")) {
            var p=pending.direct(q);
            assertTrue(p.clarify());
            assertFalse(p.state().filter().repeat());
        }
        assertTrue(pending.direct("可以").state().filter().repeat());
        assertTrue(pending.withoutOptions().direct("可以").clarify());
        assertNull(pending.direct("龙井可以怎么泡？"));
    }
    @Test void unrelatedTopicExpiresOfferButKeepsFilter() {
        var pending=state.update(original,List.of(),List.of(new Option("repeat",null,"允许重复推荐")));
        var tea=new Result(Scope.IN_SCOPE,Intent.BREW_GUIDE,"龙井","如何泡龙井");
        var next=pending.resolve(new Change(tea,Map.of(),"如何泡龙井")).state();
        assertEquals(original,next.filter());
        assertTrue(next.options().isEmpty());
        assertTrue(next.direct("可以").clarify());
    }
    @Test void similarityDoesNotDowngradeEverExclusion() {
        var f=new Filter("红茶","清淡",FavoriteMode.EXCLUDE_EVER,false,false,null,List.of(),List.of(),1);
        var b=new Result(Scope.IN_SCOPE,Intent.RECOMMEND,null,"与收藏相似",1,FavoriteMode.SIMILAR_NEW,
                RecommendationAction.REFINE,null,null);
        assertEquals("SIMILAR_EXCLUDE_EVER",f.merge(new Change(b,Map.of("similar","相似"),"与收藏相似")).mode());
    }
    @Test void newLabelCannotResetAndExplicitRestartWorks() {
        var b=new Result(Scope.IN_SCOPE,Intent.RECOMMEND,null,"适中",1,FavoriteMode.NONE,RecommendationAction.NEW,null,"适中");
        var changed=state.resolve(new Change(b,Map.of("strength","适中"),"口味调到适中")).state();
        assertEquals(original,changed.direct("清淡").state().filter());
        var reset=state.resolve(new Change(b,Map.of("strength","适中"),"重新开始，适中")).state();
        assertNull(reset.filter().category());
        assertEquals(state.seen(),reset.seen());
    }
    @Test void invalidFieldEvidenceRejected() {
        var client=mock(DeepSeekClient.class);
        var classifier=new TeaQuestionClassifier(client,new JsonMapper());
        String bad="""
            {"base":{"scope":"IN_SCOPE","intent":"RECOMMEND","teaName":null,"query":"适中",
            "recommendCount":1,"favoriteMode":"NONE","recommendationAction":"REFINE",
            "requiredCategory":null,"requiredStrength":null},"delta":{"category":"适中"}}
            """;
        when(client.complete(anyString(),anyString(),anyInt())).thenReturn(bad);
        var plan = state.resolve(classifier.changes("口味调到适中", List.of(), true));
        assertTrue(plan.clarify());
        assertTrue(plan.clarification().contains("茶类"));
        assertEquals(original, plan.state().filter());
    }
    @Test void someTeasIsValidCountEvidenceAlongsideOtherRequirements() {
        var client = mock(DeepSeekClient.class);
        var classifier = new TeaQuestionClassifier(client, new JsonMapper());
        when(client.complete(anyString(), anyString(), anyInt())).thenReturn("""
                {"base":{"scope":"IN_SCOPE","intent":"RECOMMEND","teaName":null,"query":"推荐适合我的茶，预算100元",
                "recommendCount":3,"favoriteMode":"NONE","recommendationAction":"NEW",
                "requiredCategory":null,"requiredStrength":null},"delta":{"count":"一些","soft":"预算100元"}}
                """);

        var change = classifier.changes("推荐一些适合我的茶叶，预算100元", List.of(), false);
        var filter = State.start(9, List.of()).resolve(change).state().filter();

        assertEquals(3, filter.count());
        assertEquals(List.of("预算100元"), filter.soft());
    }
    @Test void someInATasteDescriptionDoesNotOverrideAnExplicitCount() {
        var client = mock(DeepSeekClient.class);
        var classifier = new TeaQuestionClassifier(client, new JsonMapper());
        when(client.complete(anyString(), anyString(), anyInt())).thenReturn("""
                {"base":{"scope":"IN_SCOPE","intent":"RECOMMEND","teaName":null,"query":"推荐两款不那么苦的茶叶",
                "recommendCount":2,"favoriteMode":"NONE","recommendationAction":"NEW",
                "requiredCategory":null,"requiredStrength":null},"delta":{"count":"两款","soft":"苦味少一些"}}
                """);

        var change = classifier.changes("推荐两款苦味少一些的茶叶", List.of(), false);

        assertEquals(2, change.base().recommendCount());
    }
    @Test void otherCategoryIsConcreteAndRetainsOtherConstraints() {
        var options=original.diagnose(true,f->"青茶".equals(f.category()));
        var next=state.update(original,List.of(),options).direct("尝试其他茶类").state().filter();
        assertEquals("青茶",next.category());
        assertEquals(original.favorite(),next.favorite());
        assertEquals(original.strength(),next.strength());
    }
    @Test void replaceAromaAlone() {
        var f=new Filter("红茶","清淡",FavoriteMode.NONE,false,false,null,List.of(),List.of("花香、不苦"),1);
        var b=new Result(Scope.IN_SCOPE,Intent.RECOMMEND,null,"花香换成果香");
        var merged=f.merge(new Change(b,Map.of("removeSoft","花香","soft","果香"),"花香换成果香"));
        assertEquals(List.of("不苦","果香"),merged.soft());
    }
    @Test void removingPreferenceDoesNotCorruptSimilarOne() {
        var f=new Filter("红茶","清淡",FavoriteMode.NONE,false,false,null,List.of(),
                List.of("花香","桂花香","不苦"),1);
        var b=new Result(Scope.IN_SCOPE,Intent.RECOMMEND,null,"花香换成果香");
        var merged=f.merge(new Change(b,Map.of("removeSoft","花香","soft","果香"),"花香换成果香"));
        assertEquals(List.of("桂花香","不苦","果香"),merged.soft());
    }

    @Test void classifierRejectsOppositeNameAndFavoriteIntent() {
        var client=mock(DeepSeekClient.class);
        var classifier=new TeaQuestionClassifier(client,new JsonMapper());
        String json="""
            {"base":{"scope":"IN_SCOPE","intent":"RECOMMEND","teaName":"龙井","query":"推荐",
            "recommendCount":null,"favoriteMode":"NONE","recommendationAction":"REFINE",
            "requiredCategory":null,"requiredStrength":null},"delta":{"include":"龙井"}}
            """;
        when(client.complete(anyString(),anyString(),anyInt())).thenReturn(json);
        for (String q : List.of("不要龙井","不想喝龙井","龙井不要","龙井我不想喝","龙井我也不推荐"))
            assertTrue(state.resolve(classifier.changes(q, List.of(), true)).clarify());
        assertDoesNotThrow(()->classifier.changes("指定龙井",List.of(),true));
        when(client.complete(anyString(),anyString(),anyInt())).thenReturn(json.replace("include","exclude"));
        assertDoesNotThrow(()->classifier.changes("不要龙井",List.of(),true));
        assertTrue(state.resolve(classifier.changes("指定龙井", List.of(), true)).clarify());

        String favorite="""
            {"base":{"scope":"IN_SCOPE","intent":"RECOMMEND","teaName":null,"query":"推荐",
            "recommendCount":null,"favoriteMode":"ONLY_CURRENT","recommendationAction":"REFINE",
            "requiredCategory":null,"requiredStrength":null},"delta":{"favorite":"已收藏"}}
            """;
        when(client.complete(anyString(),anyString(),anyInt())).thenReturn(favorite);
        assertEquals(FavoriteMode.EXCLUDE_CURRENT, classifier.changes("不要已收藏的茶", List.of(), true).base().favoriteMode());
        assertTrue(state.resolve(classifier.changes("不要只推荐已收藏的茶", List.of(), true)).clarify());
        assertDoesNotThrow(()->classifier.changes("只推荐已收藏的茶",List.of(),true));
        when(client.complete(anyString(),anyString(),anyInt())).thenReturn(favorite.replace("已收藏","收藏"));
        assertDoesNotThrow(()->classifier.changes("推荐我收藏的茶",List.of(),true));
        assertEquals(FavoriteMode.EXCLUDE_CURRENT, classifier.changes("推荐我收藏的茶我不想喝", List.of(), true).base().favoriteMode());
        when(client.complete(anyString(),anyString(),anyInt())).thenReturn(favorite.replace("ONLY_CURRENT","EXCLUDE_CURRENT"));
        assertDoesNotThrow(()->classifier.changes("不要已收藏的茶",List.of(),true));
        assertEquals(FavoriteMode.ONLY_CURRENT, classifier.changes("只推荐已收藏的茶", List.of(), true).base().favoriteMode());
    }

    @Test void derivesCountFromEvidenceWhenModelOmitsOrMisstatesTheValue() {
        var client=mock(DeepSeekClient.class);
        var classifier=new TeaQuestionClassifier(client,new JsonMapper());
        String json="""
            {"base":{"scope":"IN_SCOPE","intent":"RECOMMEND","teaName":null,"query":"推荐",
            "recommendCount":null,"favoriteMode":"NONE","recommendationAction":"REFINE",
            "requiredCategory":null,"requiredStrength":null},"delta":{"count":"一款"}}
            """;
        when(client.complete(anyString(),anyString(),anyInt())).thenReturn(json);
        assertEquals(1, classifier.changes("推荐一款", List.of(), true).base().recommendCount());
        when(client.complete(anyString(),anyString(),anyInt())).thenReturn(json.replace("Count\":null","Count\":0"));
        assertEquals(1, classifier.changes("推荐一款", List.of(), true).base().recommendCount());
        when(client.complete(anyString(),anyString(),anyInt())).thenReturn(json.replace("Count\":null","Count\":1"));
        assertEquals(1,classifier.changes("推荐一款",List.of(),true).base().recommendCount());
    }

    @Test void categoryAndStrengthNegationDoNotBecomePositiveFilters() {
        var client=mock(DeepSeekClient.class);
        var classifier=new TeaQuestionClassifier(client,new JsonMapper());
        String category="""
            {"base":{"scope":"IN_SCOPE","intent":"RECOMMEND","teaName":null,"query":"推荐",
            "recommendCount":null,"favoriteMode":"NONE","recommendationAction":"REFINE",
            "requiredCategory":"绿茶","requiredStrength":null},"delta":{"category":"绿茶"}}
            """;
        when(client.complete(anyString(),anyString(),anyInt())).thenReturn(category);
        assertDoesNotThrow(()->classifier.changes("推荐绿茶",List.of(),true));
        assertTrue(state.resolve(classifier.changes("不要绿茶", List.of(), true)).clarify());
        assertTrue(state.resolve(classifier.changes("绿茶我不想喝", List.of(), true)).clarify());
        String strength="""
            {"base":{"scope":"IN_SCOPE","intent":"RECOMMEND","teaName":null,"query":"推荐",
            "recommendCount":null,"favoriteMode":"NONE","recommendationAction":"REFINE",
            "requiredCategory":null,"requiredStrength":"浓厚"},"delta":{"strength":"浓厚"}}
            """;
        when(client.complete(anyString(),anyString(),anyInt())).thenReturn(strength);
        assertDoesNotThrow(()->classifier.changes("选择浓厚",List.of(),true));
        assertTrue(state.resolve(classifier.changes("不要浓厚", List.of(), true)).clarify());
        assertTrue(state.resolve(classifier.changes("不太浓厚", List.of(), true)).clarify());
    }
    @Test void quantityEvidenceMustCoverEntireNumber() {
        var client=mock(DeepSeekClient.class);
        var classifier=new TeaQuestionClassifier(client,new JsonMapper());
        String count="""
            {"base":{"scope":"IN_SCOPE","intent":"RECOMMEND","teaName":null,"query":"推荐",
            "recommendCount":2,"favoriteMode":"NONE","recommendationAction":"REFINE",
            "requiredCategory":null,"requiredStrength":null},"delta":{"count":"二款"}}
            """;
        when(client.complete(anyString(),anyString(),anyInt())).thenReturn(count);
        assertTrue(state.resolve(classifier.changes("推荐十二款", List.of(), true)).clarify());
        assertTrue(state.resolve(classifier.changes("推荐二十款", List.of(), true)).clarify());
        assertEquals(2,classifier.changes("推荐二款",List.of(),true).base().recommendCount());
        when(client.complete(anyString(),anyString(),anyInt())).thenReturn(count.replace("二款","2款"));
        assertTrue(state.resolve(classifier.changes("推荐12款", List.of(), true)).clarify());
        when(client.complete(anyString(),anyString(),anyInt())).thenReturn(count.replace("二款","十二款").replace("Count\":2","Count\":12"));
        assertEquals(3,classifier.changes("推荐十二款",List.of(),true).base().recommendCount());
    }

    @Test void snapshotIntegrity() {
        var mapper=new JsonMapper();
        var token=encode(mapper,"test-key",state);
        assertEquals(state,read(mapper,"test-key",9,token,List.of()));
        assertThrows(RuntimeException.class,()->read(mapper,"test-key",8,token,List.of()));
        assertThrows(RuntimeException.class,()->read(mapper,"test-key",9,token+"a",List.of()));
        var expired=encode(mapper,"test-key",new State(9,0,original,List.of(),List.of()));
        assertThrows(RuntimeException.class,()->read(mapper,"test-key",9,expired,List.of()));
    }
    @Test void explicitNameSurvivesExcludingFavoritesAndAliasesAreCanonical() {
        var client=mock(DeepSeekClient.class);
        var classifier=new TeaQuestionClassifier(client,new JsonMapper());
        String json="""
            {"base":{"scope":"IN_SCOPE","intent":"RECOMMEND","teaName":"铁观音",
            "query":"指定铁观音，排除已收藏","recommendCount":1,"favoriteMode":"EXCLUDE_CURRENT",
            "recommendationAction":"NEW","requiredCategory":"乌龙茶","requiredStrength":"浓烈"},
            "delta":{"include":"铁观音","category":"乌龙茶","strength":"浓烈","favorite":"排除已收藏"}}
            """;
        when(client.complete(anyString(),anyString(),anyInt())).thenReturn(json);
        var c=classifier.changes("乌龙茶浓烈，指定铁观音，排除已收藏",List.of(),false);
        var f=state.resolve(c).state().filter();
        assertEquals("青茶",f.category());
        assertEquals("浓厚",f.strength());
        assertEquals("铁观音",f.name());
        assertEquals("花草",com.example.backend.enums.TeaCategory.normalize("花茶"));
        assertTrue(state.resolve(classifier.changes("改为适中", List.of(), true)).clarify());
    }

    @Test void minimalFencedClassificationComposesGroundedFieldsWithoutDuplicateValues() {
        var client = mock(DeepSeekClient.class);
        var classifier = new TeaQuestionClassifier(client, new JsonMapper());
        when(client.complete(anyString(), anyString(), anyInt())).thenReturn("""
                ```json
                {"base":{"scope":"IN_SCOPE","intent":"RECOMMEND"},
                 "delta":{"favorite":"从未收藏过","untried":"没记录过","category":"乌龙茶",
                          "count":"两款","soft":["有花香","不太苦"],"metadata":true}}
                ```
                """);
        var change = classifier.changes("能给我选两款乌龙茶吗？从未收藏过、没记录过，要有花香，不太苦", List.of(), false);
        var plan = State.start(9, List.of()).resolve(change);

        assertFalse(plan.clarify());
        assertEquals(new Filter("青茶", null, FavoriteMode.EXCLUDE_EVER, false, false, null, List.of(),
                List.of("有花香", "不太苦"), 2, true), plan.state().filter());
    }

    @Test void clarificationKeepsConfirmedFieldsAndAsksOnlyAboutTheUnresolvedField() {
        var client = mock(DeepSeekClient.class);
        var classifier = new TeaQuestionClassifier(client, new JsonMapper());
        when(client.complete(anyString(), anyString(), anyInt())).thenReturn("""
                {"base":{"scope":"IN_SCOPE","intent":"RECOMMEND"},
                 "delta":{"category":"绿茶","strength":"浓厚","favorite":"允许已收藏"}}
                """);

        var change = classifier.changes("换成绿茶，清淡或浓厚都在考虑", List.of(), true);
        var plan = state.resolve(change);

        assertTrue(plan.clarify());
        assertEquals("绿茶", plan.state().filter().category());
        assertEquals(original.favorite(), plan.state().filter().favorite());
        assertTrue(plan.clarification().contains("收藏范围"));
    }

    @Test void recognizesCatalogCategoryWhenExtractorLabelsItAsATeaName() {
        var client = mock(DeepSeekClient.class);
        var classifier = new TeaQuestionClassifier(client, new JsonMapper());
        when(client.complete(anyString(), anyString(), anyInt())).thenReturn("""
                {"base":{"scope":"IN_SCOPE","intent":"RECOMMEND","recommendationAction":"REFINE"},
                 "delta":{"include":"绿茶","clearName":"改到绿茶"}}
                """);

        var plan = State.start(9L, List.of()).update(Filter.empty(), List.of(), List.of())
                .resolve(classifier.changes("能不能把范围改到绿茶？", List.of(), true));

        assertFalse(plan.clarify());
        assertEquals("绿茶", plan.state().filter().category());
        assertNull(plan.state().filter().name());
    }

    @Test void retainingAnExistingFieldDoesNotRequireReenteringItsValue() {
        var client = mock(DeepSeekClient.class);
        var classifier = new TeaQuestionClassifier(client, new JsonMapper());
        when(client.complete(anyString(), anyString(), anyInt())).thenReturn("""
                {"base":{"scope":"IN_SCOPE","intent":"RECOMMEND"},
                 "delta":{"category":"原来的茶类","untried":"品茶记录里有的"},"clarify":["category"]}
                """);
        var plan = state.resolve(classifier.changes("沿用原来的茶类，避开品茶记录里有的", List.of(), true));
        assertFalse(plan.clarify());
        assertEquals(original.category(), plan.state().filter().category());
        assertEquals(original.strength(), plan.state().filter().strength());
        assertTrue(plan.state().filter().untried());
    }
}

