update auth.member m
   set password_enabled = false, version = m.version + 1, updated_at = now()
 where m.role = 'CUSTOMER' and m.password_enabled
   and exists (select 1 from auth.social_identity s
                where s.member_id = m.id
                  and s.created_at - m.created_at < interval '1 second'
                  and s.id < (select min(a.id) from auth.member_agreement a where a.member_id = m.id));
