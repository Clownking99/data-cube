package com.datacube.fx;

import javafx.application.Platform;
import javafx.scene.control.Tab;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

/** Application singleton; shared session survives page close, mandatory abort owns page cleanup. */
final class AgentConversationTabs {
    private final ContentTabPane tabs;
    private final AgentModelSession session;
    private final Runnable configure;
    private final java.util.function.Consumer<AgentModelSession.PreviewProposalView> scope;
    private AgentConversationPane pane;
    AgentConversationTabs(ContentTabPane tabs,AgentModelSession session,Runnable configure){
        this(tabs,session,configure,load->{});
    }
    AgentConversationTabs(ContentTabPane tabs,AgentModelSession session,Runnable configure,java.util.function.Consumer<AgentModelSession.PreviewProposalView> scope){
        this.tabs=Objects.requireNonNull(tabs);this.session=Objects.requireNonNull(session);this.configure=Objects.requireNonNull(configure);
        this.scope=Objects.requireNonNull(scope);
    }
    Tab open(){
        if(!Platform.isFxApplicationThread())throw new IllegalStateException("FX_THREAD_REQUIRED");
        if(session.state()!=AgentModelSession.State.ACTIVE)return null;
        if(pane!=null&&!pane.disposed()&&tabs.selectExistingContent(pane.getNode())){
            return ((javafx.scene.control.TabPane)tabs.getNode()).getSelectionModel().getSelectedItem();
        }
        var created=new AtomicReference<AgentConversationPane>();
        Tab tab=tabs.openManagedTab("Agent 对话",binding -> ManagedTabFactorySequence.create(
                () -> new AgentConversationPane(session,configure,scope),
                value -> {created.set(value);binding.bind(value::abortFromBackground);},
                AgentConversationPane::start,
                value -> new ContentTabPane.ManagedTabSpec(value.getNode(),() -> value.requestClose(false),
                        () -> value.requestClose(true),() -> {value.finalizeOnFx();if(pane==value)pane=null;},value::abortFromBackground)));
        if(tab!=null)pane=created.get();
        return tab;
    }
    AgentConversationPane pane(){return pane;}
}
