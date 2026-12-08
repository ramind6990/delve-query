-- Login. Users get a password (DelegatingPasswordEncoder format, "{bcrypt}..."; null = cannot log in) and the roles
-- become admin (everything) and staff (the chat only).

ALTER TABLE app_user ADD COLUMN password_hash text;

ALTER TABLE app_user DROP CONSTRAINT app_user_role_check;
UPDATE app_user SET role = 'staff' WHERE role = 'user';
ALTER TABLE app_user ADD CONSTRAINT app_user_role_check CHECK (role IN ('admin', 'staff'));

-- The two seed users: admin/admin and staff/staff. admin exists since V10 and gets its password here.
INSERT INTO app_user (username, role, password_hash)
VALUES ('admin', 'admin', '{bcrypt}$2a$10$OyR3SOYgo9fzso0d1F1HOuJQ3sHY.9zGLijpTFcqWFfwYH2mlNMEO'),
       ('staff', 'staff', '{bcrypt}$2a$10$XS1NZ3D9wB5cIO2H3e5KaeTbZDLufnSaGqLg3.Br0ZUfAqAO4LKIm')
ON CONFLICT (username) DO UPDATE SET role = EXCLUDED.role, password_hash = EXCLUDED.password_hash;
