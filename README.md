# Software Factory

  ## Overview                                                                             
                                                                                          
  
  
  A repeatable delivery system where AI agents do planning, coding, testing and review,   
  and humans own intent, constraints and approval. Work goes in as a ticket/spec/incident 
  signal; verified, releasable changes come out.                                          
                                                                                          
  ## Why It Exists                                                                        
                                                                                          
  Coding agents got fast but the SDLC around them didn't. Review queues, flaky CI and     
  ticket handoffs become the bottleneck once code generation is cheap.                    
                                                                                          
  ## Architecture Layers      
  
```                                                                                          
   Layer                   │ Component                                                    
  ─────────────────────────┼──────────────────────────────────────────────────────────────
   Intake & spec           │ Temporal Schedules + webhook starter; spec is a versioned r… 
   Orchestrator            │ Temporal workflows (one per work item) + activities (one pe… 
   Sandboxed execution     │ git worktrees + Gradle toolchains + remote build cache       
   Verification harness    │  ./gradlew check  + holdout source set (builder never sees … 
   Policy & approval gates │ Temporal signals/updates + OPA or Gradle policy task         
   Trace & audit           │ OpenTelemetry SDK + Collector; one trace per work item       
   Model gateway           │ Dedicated Temporal task queues per model/provider            
```
                                                                                          
  ## Light vs Dark Factory                                                                
                                                                                          
  • Light: humans review each PR (where most teams are today)                             
  • Dark: agents run request to production, minimal human gates; builder/verifier wall is 
  the key trust mechanism                                                                 
                                                                                          
  ## Four Designs   
```  
                                                                                          
              │ A: K8s light │ B: K8s dark        │ C: Single box   │ D: VM fleet         
  ────────────┼──────────────┼────────────────────┼─────────────────┼─────────────────────
   Isolation  │ Good         │ Strongest          │ Weakest         │ Moderate            
   Ops burden │ Medium       │ High               │ Lowest          │ Low-medium          
   Scales out │ Yes, auto    │ Yes, auto          │ No              │ Manually            
   Best for   │ Team rollout │ Low-risk repos at… │ Proving the lo… │ Mac/Linux build fa… 
 ```
                                                                                         
  ## Working Directory                                                                    
                                                                                          
   /Users/terenceschumacher/dev/december-portfolio-projects/fetch-prep/software-factory   
