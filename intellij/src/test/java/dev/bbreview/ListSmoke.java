package dev.bbreview;

import com.intellij.ui.components.JBList;
import com.intellij.ui.components.fields.ExtendableTextField;
import java.util.List;

/** Called by WindowSmoke with the synthetic inbox already attached. */
final class ListSmoke {
    @SuppressWarnings("unchecked")
    static void check(ReviewPanel panel) throws Exception {
        var list = (JBList<Row>) field(panel,"list");
        var query = (ExtendableTextField) field(panel,"query");
        var filters = (PullList.Filters) field(panel,"filters");
        List<Row> rows = (List<Row>) field(panel,"rows");
        filters.updatePeople(rows);
        Row first = rows.getFirst();
        Row second = rows.getLast();
        var cell = list.getCellRenderer().getListCellRendererComponent(list,first,0,false,false);
        require(cell.getClass().getName().contains("ReviewListCellRenderer"),"native review list renderer");
        require(filters.getQuickFilters().size()==3 && filters.authors.size()>=2 && filters.reviewers.size()>=2,
            "quick filters and people");
        var view = PullList.present(first,true);
        require(view.getId().contains(first.connection().repo()) && view.getCommentsCounter().getCount()==first.pull().commentCount(),
            "repository and comments");
        query.setText("#"+second.pull().id());
        require(list.getModel().getSize()==1 && list.getSelectedValue().equals(second),"live ID search");
        query.setText(first.connection().repo());
        require(list.getModel().getSize()==rows.size(),"repository search");
        query.setText("unmatched-review-query-082");
        require(list.isEmpty() && list.getEmptyText().getText().contains("Нет подходящих PR"),"empty search hint");
        query.setText("");
        require(list.getModel().getSize()==rows.size() && list.getSelectedIndex()>=0,"selection after reset");
        require(field(panel,"read")==null,"typing must not start a request");

        var mine = PullList.Quick.MINE.getFilter();
        var review = PullList.Quick.REVIEW.getFilter();
        require(!mine.matches(first,"") && mine.matches(second,""),"my PRs");
        require(review.matches(first,"") && !review.matches(second,""),"assigned PRs");
        require(!review.matches(new Row(first.connection(),first.pull(),null),""),"unverified identity");
        var author = new PullList.Member(first.pull().author().slug(),"author");
        var reviewer = new PullList.Member(first.pull().reviewers().getFirst().slug(),"reviewer");
        var both = new PullList.Search(null,PullList.State.OPEN,author,reviewer);
        require(both.matches(first,"") && !both.matches(second,""),"combined filters");
        require(filters.getEmptySearch().getFilterCount()==0,"reset");
        for (var state : List.of(PullList.State.MERGED,PullList.State.DECLINED)) {
            var p = first.pull();
            var closed = new Row(first.connection(),new Pull(p.id(),p.version(),p.title(),p.description(),state.name(),
                false,p.author(),p.reviewers(),p.sourceBranch(),p.targetBranch(),p.sourceHash(),p.targetHash(),
                p.sourceProject(),p.sourceRepo(),p.updated(),p.url()),first.me());
            var selected = new PullList.Search(null,state,null,null);
            require(selected.matches(closed,"") && !selected.matches(first,"")
                && !PullList.Search.OPEN.matches(closed,"") && PullList.present(closed,false).getState()!=null,
                "disjoint PR states");
        }
        list.setSelectedIndex(0);
        System.out.println("ListSmoke | native list, type-ahead, quick filters, reviewers and states OK");
    }

    private static Object field(ReviewPanel panel, String name) throws ReflectiveOperationException {
        var field = ReviewPanel.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(panel);
    }

    private static void require(boolean valid, String reason) {
        if (!valid) throw new AssertionError(reason);
    }
}
