package edu.rice.mea.icr.auth;

import edu.rice.mea.icr.db.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * Loads user from DB and builds UserDetails with authorities from UserServiceAccess.
 */
@Service
public class IcrUserDetailsService implements UserDetailsService {

    private final UserAuthRepository userAuthRepository;

    public IcrUserDetailsService(UserAuthRepository userAuthRepository) {
        this.userAuthRepository = userAuthRepository;
    }

    @Override
    public UserDetails loadUserByUsername(String username) throws UsernameNotFoundException {
        User user = userAuthRepository.findByUsername(username);
        if (user == null) {
            throw new UsernameNotFoundException("User not found: " + username);
        }
        List<String> roleNames = userAuthRepository.findRoleNamesByUserId(user.getUserId());
        List<String> serviceNames = userAuthRepository.findServiceNamesByUserId(user.getUserId());
        return new IcrUserDetails(
                user.getUserId(),
                user.getUsername(),
                user.getPasswordHash(),
                user.isActive(),
                roleNames,
                serviceNames
        );
    }
}
