package com.safiraenergia.mercadospot.repository;

import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import com.safiraenergia.mercadospot.models.Usuario;

@Repository
public interface IUsuarioRepository extends JpaRepository<Usuario, Long>{

    @Query("""
            SELECT DISTINCT u 
            FROM Usuario u
            LEFT JOIN FETCH u.roles
            WHERE u.username = :username
    """)
    Optional<Usuario> findByUsernameWithRoles(@Param("username") String username);

    Optional<Usuario> findByUsername(String username);
    Optional<Usuario> findByEmail(String email);
    Boolean existsByUsername(String username);
    Boolean existsByEmail(String email);
}
