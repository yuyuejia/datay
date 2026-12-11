package com.data.metadata;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;

class IdentifierCaseStrategyTest {

    @Test
    void defaultsToSourceForBlankOrUnknownValues() {
        assertEquals(IdentifierCaseStrategy.SOURCE, IdentifierCaseStrategy.from(null));
        assertEquals(IdentifierCaseStrategy.SOURCE, IdentifierCaseStrategy.from(" "));
        assertEquals(IdentifierCaseStrategy.SOURCE, IdentifierCaseStrategy.from("unknown"));
        assertEquals(IdentifierCaseStrategy.UPPER, IdentifierCaseStrategy.from("upper"));
        assertEquals(IdentifierCaseStrategy.LOWER, IdentifierCaseStrategy.from(" LOWER "));
    }

    @Test
    void appliesStrategyToTableAndColumns() {
        TableMeta table = new TableMeta("OrderItems");
        table.addColumn(new ColumnMeta("OrderId", "BIGINT"));
        table.addColumn(new ColumnMeta("userName", "VARCHAR"));

        IdentifierCaseStrategy.UPPER.apply(table);

        assertEquals("ORDERITEMS", table.getTable());
        assertEquals("ORDERID", table.columns().get(0).getName());
        assertEquals("USERNAME", table.columns().get(1).getName());
    }

    @Test
    void sourceKeepsOriginalNames() {
        TableMeta table = new TableMeta("OrderItems");
        table.addColumn(new ColumnMeta("OrderId", "BIGINT"));

        IdentifierCaseStrategy.SOURCE.apply(table);

        assertEquals("OrderItems", table.getTable());
        assertEquals("OrderId", table.columns().get(0).getName());
    }

    @Test
    void appliesStrategyToIndexNamesAndColumns() {
        TableMeta table = new TableMeta("OrderItems");
        table.addColumn(new ColumnMeta("UserName", "VARCHAR"));
        IndexMeta index = new IndexMeta("idx_UserName");
        index.addColumn("UserName");
        table.setIndexes(List.of(index));

        IdentifierCaseStrategy.LOWER.apply(table);

        assertEquals("idx_username", table.getIndexes().get(0).getName());
        assertEquals(List.of("username"), table.getIndexes().get(0).getColumns());
    }
}
