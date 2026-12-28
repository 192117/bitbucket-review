package dev.bbreview;

import com.intellij.collaboration.ui.codereview.avatar.CodeReviewAvatarUtils;
import com.intellij.collaboration.ui.codereview.list.*;
import com.intellij.collaboration.ui.codereview.list.search.*;
import com.intellij.collaboration.ui.util.popup.PopupItemPresentation;
import kotlin.Unit;
import kotlinx.coroutines.CoroutineScope;
import kotlinx.coroutines.flow.MutableStateFlow;

import javax.swing.*;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Bitbucket data for the platform's review list, search field and filter menus. */
final class PullList extends ReviewListSearchPanelFactory<PullList.Search, PullList.Quick, PullList.Filters> {
    private static final int FULL_FILTER_WIDTH = 320;
    private static final int PARTICIPANT_ICON = 18; // Native review-list avatar before its outline.
    private final JComponent panel;

    PullList(Filters filters,JComponent panel) {
        super(filters);
        this.panel = panel;
    }

    // Swing labels in the platform renderer may interpret remote titles and names as HTML.
    static String plain(String value) {
        return value.regionMatches(true,0,"<html>",0,6) ? "\u200B"+value : value;
    }

    private static UserPresentation user(Person person) {
        int size = CodeReviewAvatarUtils.INSTANCE.expectedIconHeight(PARTICIPANT_ICON);
        return new UserPresentation.Simple(plain(person.slug()), plain(ReviewData.shortName(person.name())),
            Ui.initials(person.name(),size));
    }

    static ReviewListItemPresentation.Simple present(Row row, boolean showRepo) {
        Pull p = row.pull();
        String id = "#"+p.id()+(showRepo ? " · "+row.connection().project()+"/"+row.connection().repo() : "");
        String state = switch (p.state()) {
            case "MERGED" -> "Влит";
            case "DECLINED" -> "Отклонён";
            case "OPEN" -> p.draft() ? "Черновик" : null;
            default -> plain(p.state());
        };
        var reviewers = NamedCollection.Companion.create("Ревьюеры",p.reviewers().stream().map(PullList::user).toList());
        var comments = p.commentCount()<0 ? null
            : new ReviewListItemPresentation.CommentsCounter(p.commentCount(),"Комментариев "+p.commentCount());
        return new ReviewListItemPresentation.Simple(plain(p.title()),id,new Date(p.created()>0 ? p.created() : p.updated()),
            user(p.author()),null,null,null,state,reviewers,null,comments,null);
    }

    enum State {
        OPEN("Открытые","Откр."), MERGED("Влитые","Влит."), DECLINED("Отклонённые","Откл.");
        final String label;
        final String shortLabel;
        State(String label,String shortLabel) { this.label = label; this.shortLabel = shortLabel; }
    }

    record Member(String slug, String name) {
        static final Member SELF = new Member("","Я");

        boolean matches(Person person, Person me) {
            String actual = slug.isEmpty() ? (me == null ? "" : me.slug()) : slug;
            return !actual.isBlank() && actual.equalsIgnoreCase(person.slug());
        }

        String label() { return plain(ReviewData.shortName(name)); }

        PopupItemPresentation presentation() {
            return new PopupItemPresentation.Simple(plain(name), Ui.initials(name,PARTICIPANT_ICON),plain(slug));
        }
    }

    record Search(String query, State state, Member author, Member reviewer) implements ReviewListSearchValue {
        static final Search OPEN = new Search(null,State.OPEN,null,null);

        @Override public String getSearchQuery() { return query; }
        @Override public int getFilterCount() {
            return (query==null || query.isBlank() ? 0 : 1) + (state==State.OPEN ? 0 : 1)
                + (author==null ? 0 : 1) + (reviewer==null ? 0 : 1);
        }

        boolean matches(Row row, String text) {
            Pull p = row.pull();
            if (!state.name().equals(p.state())) return false;
            if (author!=null && !author.matches(p.author(),row.me())) return false;
            if (reviewer!=null && p.reviewers().stream().noneMatch(r -> reviewer.matches(r,row.me()))) return false;
            return ReviewData.matches(row,text,0) || text.contains("/") &&
                (row.connection().project()+"/"+row.connection().repo()).toLowerCase(java.util.Locale.ROOT)
                    .contains(text.strip().toLowerCase(java.util.Locale.ROOT));
        }

        String summary() {
            String result = state.label;
            if (author!=null) result += " · Автор "+author.label();
            if (reviewer!=null) result += " · Ревьюер "+reviewer.label();
            if (query!=null && !query.isBlank()) result += " · "+query;
            return result;
        }
    }

    enum Quick implements ReviewListQuickFilter<Search> {
        MINE("Мои",new Search(null,State.OPEN,Member.SELF,null)),
        REVIEW("Мне на ревью",new Search(null,State.OPEN,null,Member.SELF)),
        OPEN("Открытые",Search.OPEN);

        final String label;
        private final Search value;
        Quick(String label, Search value) { this.label = label; this.value = value; }
        @Override public Search getFilter() { return value; }
    }

    // Search history stays in the tool window. Never persist search terms or account names.
    private static final class History implements ReviewListSearchHistoryModel<Search> {
        final List<Search> history = new ArrayList<>();
        private Search last;
        @Override public Search getLastFilter() { return last; }
        @Override public void setLastFilter(Search value) { last = value; }
        @Override public List<Search> getHistory() { return List.copyOf(history); }
        @Override public void add(Search value) {
            history.remove(value);
            history.addFirst(value);
            if (history.size()>10) history.removeLast();
        }
    }

    static final class Filters extends ReviewListSearchPanelViewModelBase<Search,Quick> {
        final MutableStateFlow<State> state = partialState(getSearchState(),Search::state,
            (s,value) -> new Search(s.query(),value==null ? State.OPEN : value,s.author(),s.reviewer()));
        final MutableStateFlow<Member> author = partialState(getSearchState(), Search::author,
            (s,value) -> new Search(s.query(),s.state(),value,s.reviewer()));
        final MutableStateFlow<Member> reviewer = partialState(getSearchState(), Search::reviewer,
            (s,value) -> new Search(s.query(),s.state(),s.author(),value));
        final List<Member> authors = new ArrayList<>();
        final List<Member> reviewers = new ArrayList<>();

        Filters(CoroutineScope scope) { super(scope,new History(),Search.OPEN,Search.OPEN); }

        @Override public List<Quick> getQuickFilters() { return List.of(Quick.values()); }
        @Override protected Search withQuery(Search s, String query) {
            return new Search(query==null || query.isEmpty() ? null : query,s.state(),s.author(),s.reviewer());
        }

        Search value() { return getSearchState().getValue(); }

        void clearPeople() {
            var s = value();
            getSearchState().setValue(new Search(s.query(),s.state(),null,null));
        }

        void updatePeople(List<Row> rows) {
            Map<String,Member> a = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            Map<String,Member> r = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            for (Row row : rows) {
                add(a,row.pull().author());
                row.pull().reviewers().forEach(p -> add(r,p));
            }
            authors.clear();
            reviewers.clear();
            if (rows.stream().anyMatch(row -> row.me()!=null)) {
                authors.add(Member.SELF);
                reviewers.add(Member.SELF);
            }
            authors.addAll(a.values());
            reviewers.addAll(r.values());
        }

        private static void add(Map<String,Member> members, Person p) {
            if (!p.slug().isBlank()) members.put(p.name()+"\0"+p.slug(),new Member(p.slug(),p.name()));
        }
    }

    @Override protected String getShortText(Search value) { return value.summary(); }
    @Override protected String getQuickFilterTitle(Quick filter) { return filter.label; }
    @Override protected List<JComponent> createFilters(CoroutineScope scope) {
        Filters f = getVm();
        var state = new DropDownComponentFactory<>(f.state).create(scope,State.OPEN.label,List.of(State.values()),
            () -> Unit.INSTANCE,s -> panel.getWidth()<ReviewStyle.px(FULL_FILTER_WIDTH) ? s.shortLabel : s.label,
            s -> new PopupItemPresentation.Simple(s.label,null,null));
        state.setToolTipText("Статус PR · открытые, влитые или отклонённые");
        return List.of(state,
            new DropDownComponentFactory<>(f.author).create(scope,"Автор",f.authors,
                () -> Unit.INSTANCE,Member::label,Member::presentation),
            new DropDownComponentFactory<>(f.reviewer).create(scope,"Ревьюер",f.reviewers,
                () -> Unit.INSTANCE,Member::label,Member::presentation));
    }
}
