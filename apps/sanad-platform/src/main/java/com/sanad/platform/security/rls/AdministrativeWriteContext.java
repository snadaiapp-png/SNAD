package com.sanad.platform.security.rls;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;
public final class AdministrativeWriteContext {
  private AdministrativeWriteContext() {}
  public static void bind(JdbcTemplate jdbc,String table,String operation) {
    String topology=jdbc.queryForObject("SELECT current_setting('sanad.deployment_topology', true)",String.class);
    if (!"separated".equals(topology)) return;
    if (!TransactionSynchronizationManager.isActualTransactionActive()) throw new IllegalStateException("Administrative write binding requires an active transaction");
    String scope=normalize(table)+":"+normalize(operation);
    TenantContextSigner signer=TenantRlsRuntimePolicy.current().signer();
    if (signer==null) throw new IllegalStateException("Administrative write binding refused: HMAC signer unavailable");
    Slot slot=jdbc.queryForObject("SELECT ctx_txid, ctx_pid FROM public.app_tenant_ctx_slot()",(rs,n)->new Slot(rs.getString("ctx_txid"),rs.getInt("ctx_pid")));
    String mac=signer.macHexScope("B02B:"+scope,slot.txid(),slot.pid());
    Boolean bound=jdbc.queryForObject("SELECT public.app_bind_admin_write_ctx(?, ?)",Boolean.class,scope,mac);
    if (!Boolean.TRUE.equals(bound)) throw new IllegalStateException("Administrative write binding was not confirmed");
  }
  private static String normalize(String v) {
    if(v==null||!v.matches("^[A-Za-z0-9_]+$")) throw new IllegalArgumentException("Invalid administrative write scope");
    return v.toLowerCase(java.util.Locale.ROOT);
  }
  private record Slot(String txid,int pid){}
}
