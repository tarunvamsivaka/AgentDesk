# Consumer ProGuard rules for agent

# Agent Policy Engine & Intent Invariants
-keep class com.agentdesk.agent.policy.PolicyEngine { *; }
-keepclassmembers class com.agentdesk.agent.policy.PolicyEngine {
    public static ** FORBIDDEN_INTENTS;
}
-keep class com.agentdesk.agent.rule.Intents { *; }
