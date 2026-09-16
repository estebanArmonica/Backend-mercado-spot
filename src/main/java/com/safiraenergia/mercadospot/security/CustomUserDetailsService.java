package com.safiraenergia.mercadospot.security;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;

import com.safiraenergia.mercadospot.models.Usuario;
import com.safiraenergia.mercadospot.repository.IUsuarioRepository;

import lombok.extern.slf4j.Slf4j;

@Slf4j
@Service
public class CustomUserDetailsService implements UserDetailsService{
    
    private final IUsuarioRepository userRepo;

    @Autowired
    public CustomUserDetailsService(IUsuarioRepository userRepo){
        this.userRepo = userRepo;
    }

    @Override
    public UserDetails loadUserByUsername(String username) throws UsernameNotFoundException {
        Usuario user = userRepo.findByUsernameWithRoles(username)
                .orElseThrow(() -> {
                    log.warn("User not found: {} ", username);
                    return new UsernameNotFoundException("User not found: " + username);
                });

        if(!Boolean.TRUE.equals(user.getIsActive())){
            log.warn("User is disabled: {}", username);
            throw new UsernameNotFoundException("User is disabled: " + username);
        }
        return new CustomUserDetails(user);
    }
    
}
