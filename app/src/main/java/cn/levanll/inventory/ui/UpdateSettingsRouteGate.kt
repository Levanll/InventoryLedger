package cn.levanll.inventory.ui

/**
 * Main-confined exact route capability. Parent is published/revoked by the
 * actual Stats owner; the concrete Settings route object independently
 * rejects replaced root/child/disposed pages. No caller predicate.
 */
internal class UpdateSettingsRouteGate {
    internal class Lease internal constructor(internal val parent:Any,internal val foreground:Any,
        internal val routes:RemovedSettingsRoutes,internal val root:RemovedSettingsPage.Root)
    /** One attempted explicit permission navigation per exact foreground/selection. */
    internal class NavigationAttempt {
        private var foreground:Any?=null
        private var selection:Any?=null
        fun canAttempt(lease:Lease,expected:Any):Boolean=foreground!==lease.foreground||selection!==expected
        fun reserve(lease:Lease,expected:Any):Boolean {
            if(!canAttempt(lease,expected))return false
            foreground=lease.foreground;selection=expected
            return true
        }
    }
    private var parent:Any?=null
    private var active:Lease?=null

    fun attachParent(expected:Any){
        if(parent!==expected){active=null;parent=expected}
    }
    fun detachParent(expected:Any){
        if(parent===expected){active=null;parent=null}
    }
    fun clearParent(){active=null;parent=null}
    fun invalidateRoot(){active=null}

    fun attachRoot(expectedParent:Any,foreground:Any,routes:RemovedSettingsRoutes,
        root:RemovedSettingsPage.Root):Lease? {
        if(parent!==expectedParent||!routes.isCurrent(root))return null
        val old=active
        if(old!=null&&old.parent===expectedParent&&old.foreground===foreground&&old.routes===routes&&old.root===root)
            return old
        return Lease(expectedParent,foreground,routes,root).also{active=it}
    }
    fun detachRoot(expected:Lease){if(active===expected)active=null}
    fun current(expected:Lease,foreground:Any):Boolean =
        active===expected&&parent===expected.parent&&expected.foreground===foreground&&expected.routes.isCurrent(expected.root)
}
