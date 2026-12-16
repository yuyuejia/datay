package com.data.datafusion.service.metric;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * {@link MetricAggregateFilterRewriter} 的单元测试。
 */
class MetricAggregateFilterRewriterTest {

    private static final String PREDICATE = "f.order_status = 'PAID'";

    @Test
    void shouldAppendFilterClauseToEachAggregate() {
        String sql = MetricAggregateFilterRewriter.withFilterClause("SUM(amount) - SUM(cost)", PREDICATE);

        assertThat(sql).isEqualTo(
            "(SUM(amount) FILTER (WHERE f.order_status = 'PAID') - SUM(cost) FILTER (WHERE f.order_status = 'PAID'))"
        );
    }

    @Test
    void shouldRewriteAggregateAsConditionalAggregate() {
        String sql = MetricAggregateFilterRewriter.withConditionalAggregate("SUM(amount)", PREDICATE);

        assertThat(sql).isEqualTo("(SUM(CASE WHEN f.order_status = 'PAID' THEN amount END))");
    }

    @Test
    void shouldRewriteCountStar() {
        String sql = MetricAggregateFilterRewriter.withConditionalAggregate("COUNT(*)", PREDICATE);

        assertThat(sql).isEqualTo("(COUNT(CASE WHEN f.order_status = 'PAID' THEN 1 END))");
    }

    @Test
    void shouldWrapEachDistinctCountArgument() {
        String sql = MetricAggregateFilterRewriter.withConditionalAggregate("COUNT(DISTINCT customer_sk, product_sk)", PREDICATE);

        assertThat(sql).isEqualTo(
            "(COUNT(DISTINCT CASE WHEN f.order_status = 'PAID' THEN customer_sk END, " +
            "CASE WHEN f.order_status = 'PAID' THEN product_sk END))"
        );
    }

    @Test
    void shouldKeepAggregateSeparatorOutsideCaseExpression() {
        String sql = MetricAggregateFilterRewriter.withConditionalAggregate("STRING_AGG(name, ',')", PREDICATE);

        assertThat(sql).isEqualTo("(STRING_AGG(CASE WHEN f.order_status = 'PAID' THEN name END, ','))");
    }

    @Test
    void shouldKeepGroupConcatSeparatorClause() {
        String sql = MetricAggregateFilterRewriter.withConditionalAggregate("GROUP_CONCAT(name SEPARATOR ',')", PREDICATE);

        assertThat(sql).isEqualTo("(GROUP_CONCAT(CASE WHEN f.order_status = 'PAID' THEN name END SEPARATOR ','))");
    }

    @Test
    void shouldRewriteAggregateNestedInScalarFunction() {
        String sql = MetricAggregateFilterRewriter.withConditionalAggregate("ROUND(SUM(amount), 2)", PREDICATE);

        assertThat(sql).isEqualTo("(ROUND(SUM(CASE WHEN f.order_status = 'PAID' THEN amount END), 2))");
    }

    @Test
    void shouldReturnOriginalFormulaWhenNoAggregateFound() {
        assertThat(MetricAggregateFilterRewriter.withConditionalAggregate("amount + 1", PREDICATE)).isEqualTo("(amount + 1)");
        assertThat(MetricAggregateFilterRewriter.withFilterClause("amount + 1", PREDICATE)).isEqualTo("(amount + 1)");
    }

    @Test
    void shouldNotRewriteAggregateTextInsideStringLiteral() {
        String sql = MetricAggregateFilterRewriter.withConditionalAggregate("'SUM(amount)'", PREDICATE);

        assertThat(sql).isEqualTo("('SUM(amount)')");
    }

    @Test
    void shouldDetectAggregateFunctions() {
        assertThat(MetricAggregateFilterRewriter.hasAggregateFunction("ROUND(SUM(amount), 2)")).isTrue();
        assertThat(MetricAggregateFilterRewriter.hasAggregateFunction("count(distinct customer_sk)")).isTrue();
        assertThat(MetricAggregateFilterRewriter.hasAggregateFunction("amount + 1")).isFalse();
        assertThat(MetricAggregateFilterRewriter.hasAggregateFunction("'SUM(amount)'")).isFalse();
    }
}
